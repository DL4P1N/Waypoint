package io.github.dl4p1n.waypoint.core.money

/**
 * How a [Decimal] drops digits, as java.math.RoundingMode does.
 */
enum class RoundingMode {
  /** Away from zero. */
  UP,

  /** Toward zero (truncation). */
  DOWN,

  /** Toward positive infinity. */
  CEILING,

  /** Toward negative infinity. */
  FLOOR,

  /** To the nearest; a half goes away from zero. */
  HALF_UP,

  /** To the nearest; a half goes toward zero. */
  HALF_DOWN,

  /** To the nearest; a half goes to the even neighbour (banker's rounding). */
  HALF_EVEN,

  /** No rounding allowed: throws ArithmeticException if digits would be lost. */
  UNNECESSARY,
}

/** A number of significant digits and how to round to them, as java.math.MathContext. */
data class MathContext(val precision: Int, val roundingMode: RoundingMode = RoundingMode.HALF_UP) {
  init {
    require(precision >= 0) { "Digits < 0" }
  }
}

/**
 * An exact decimal number, `unscaled × 10^-scale`, that does what java.math.BigDecimal does, digit for digit, so the
 * iPhone's money matches Android's and the PC's. It covers the operations the budget and work code use: parsing,
 * add, subtract, multiply, divide to a scale or to a [MathContext], setScale, round, the point moves,
 * stripTrailingZeros, compareTo, signum, negate, abs, and the plain and canonical text.
 *
 * As with BigDecimal, [equals] minds the scale ("2.0" is not "2.00"); [compareTo] doesn't.
 */
class Decimal private constructor(private val unscaled: BigInt, val scale: Int) : Comparable<Decimal> {

  /** -1, 0 or 1. */
  fun signum(): Int = unscaled.sign

  /** The number of digits in the unscaled value; 1 for zero. */
  fun precision(): Int = unscaled.digitCount

  /** The unscaled value, as a whole Decimal (scale 0). */
  fun unscaledValue(): Decimal = Decimal(unscaled, 0)

  fun negate(): Decimal = if (unscaled.isZero) this else Decimal(unscaled.negate(), scale)

  fun abs(): Decimal = if (unscaled.sign < 0) negate() else this

  /** The exact sum, at the larger of the two scales. */
  fun add(other: Decimal): Decimal =
    when {
      scale == other.scale -> Decimal(unscaled + other.unscaled, scale)
      scale > other.scale -> Decimal(unscaled + other.unscaled.timesTenPow(scale - other.scale), scale)
      else -> Decimal(unscaled.timesTenPow(other.scale - scale) + other.unscaled, other.scale)
    }

  /** The exact difference, at the larger of the two scales. */
  fun subtract(other: Decimal): Decimal = add(other.negate())

  /** The exact product, at the sum of the two scales. */
  fun multiply(other: Decimal): Decimal = Decimal(unscaled * other.unscaled, checkScale(scale.toLong() + other.scale))

  /** This divided by [divisor], rounded to [scale] places with [mode]: BigDecimal.divide(divisor, scale, mode). */
  fun divide(divisor: Decimal, scale: Int, mode: RoundingMode): Decimal {
    if (divisor.unscaled.isZero) throw ArithmeticException(if (unscaled.isZero) "Division undefined" else "Division by zero")
    // this / divisor × 10^scale = (u1 / u2) × 10^(scale - s1 + s2)
    val power = scale.toLong() - this.scale + divisor.scale
    var numerator = unscaled
    var denominator = divisor.unscaled
    if (power >= 0) numerator = numerator.timesTenPow(power.toInt()) else denominator = denominator.timesTenPow((-power).toInt())
    if (denominator.sign < 0) {
      numerator = numerator.negate()
      denominator = denominator.negate()
    }
    return Decimal(roundedQuotient(numerator, denominator, mode), scale)
  }

  /** This divided by [divisor], rounded with [mode] to this number's scale: BigDecimal.divide(divisor, mode). */
  fun divide(divisor: Decimal, mode: RoundingMode): Decimal = divide(divisor, scale, mode)

  /**
   * This divided by [divisor] to [mc]'s precision: BigDecimal.divide(divisor, mc). An exact quotient keeps no more
   * trailing zeros than the preferred scale (this scale minus the divisor's) allows.
   */
  fun divide(divisor: Decimal, mc: MathContext): Decimal {
    val mcp = mc.precision
    require(mcp > 0) { "Unlimited precision division is not supported" }
    val preferredScale = scale.toLong() - divisor.scale
    if (divisor.unscaled.isZero) throw ArithmeticException(if (unscaled.isZero) "Division undefined" else "Division by zero")
    if (unscaled.isZero) return Decimal(BigInt.ZERO, saturate(preferredScale))
    val xPrecision = precision()
    var yPrecision = divisor.precision()
    // Shift so the quotient lands with mcp digits (or mcp + 1 for a quotient of exactly 10^mcp, which doRound fixes):
    // compare the two magnitudes as if both were 0.ddd.
    if (compareNormalized(unscaled, xPrecision, divisor.unscaled, yPrecision) > 0) yPrecision -= 1
    val resultScale = checkScale(preferredScale + yPrecision - xPrecision + mcp)
    val power = resultScale.toLong() - scale + divisor.scale
    var numerator = unscaled
    var denominator = divisor.unscaled
    if (power >= 0) numerator = numerator.timesTenPow(power.toInt()) else denominator = denominator.timesTenPow((-power).toInt())
    if (denominator.sign < 0) {
      numerator = numerator.negate()
      denominator = denominator.negate()
    }
    val (q, r) = numerator.divRem(denominator)
    val quotient =
      if (r.isZero) stripZerosTo(q, resultScale, preferredScale)
      else Decimal(roundAfter(q, r, denominator, mc.roundingMode), resultScale)
    return quotient.round(mc)
  }

  /** This rounded to [mc]'s precision, keeping the scale where nothing is dropped: BigDecimal.round(mc). */
  fun round(mc: MathContext): Decimal {
    if (mc.precision == 0) return this
    var value = this
    var drop = value.precision() - mc.precision
    while (drop > 0) {
      val newScale = checkScale(value.scale.toLong() - drop)
      value = Decimal(roundedQuotient(value.unscaled, BigInt.tenPow(drop), mc.roundingMode), newScale)
      drop = value.precision() - mc.precision
    }
    return value
  }

  /** This at [newScale] places, rounding with [mode] if digits are dropped. */
  fun setScale(newScale: Int, mode: RoundingMode = RoundingMode.UNNECESSARY): Decimal =
    when {
      newScale == scale -> this
      newScale > scale -> Decimal(unscaled.timesTenPow(newScale - scale), newScale)
      else -> Decimal(roundedQuotient(unscaled, BigInt.tenPow(scale - newScale), mode), newScale)
    }

  /** The point moved [n] places left; the result's scale is never below zero. */
  fun movePointLeft(n: Int): Decimal {
    if (n == 0) return this
    val moved = Decimal(unscaled, checkScale(scale.toLong() + n))
    return if (moved.scale < 0) moved.setScale(0) else moved
  }

  /** The point moved [n] places right; the result's scale is never below zero. */
  fun movePointRight(n: Int): Decimal {
    if (n == 0) return this
    val moved = Decimal(unscaled, checkScale(scale.toLong() - n))
    return if (moved.scale < 0) moved.setScale(0) else moved
  }

  /** This times 10^[n], by moving the scale alone (which may go below zero). */
  fun scaleByPowerOfTen(n: Int): Decimal = Decimal(unscaled, checkScale(scale.toLong() - n))

  /** The same value with trailing zeros dropped; the scale may go below zero. Zero becomes plain 0. */
  fun stripTrailingZeros(): Decimal = if (unscaled.isZero) ZERO else stripZerosTo(unscaled, scale, Long.MIN_VALUE)

  /** The whole part (the fraction dropped toward zero) as a Long. Throws if it doesn't fit. */
  fun toLong(): Long {
    val whole = if (scale <= 0) unscaled.timesTenPow(-scale) else unscaled.divRem(BigInt.tenPow(scale)).first
    return whole.toLongOrNull() ?: throw ArithmeticException("Out of Long range: ${toPlainString()}")
  }

  /** The whole part (the fraction dropped toward zero) as an Int. Throws if it doesn't fit. */
  fun toInt(): Int {
    val value = toLong()
    if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) throw ArithmeticException("Out of Int range: ${toPlainString()}")
    return value.toInt()
  }

  /** The nearest Double. */
  fun toDouble(): Double = toString().toDouble()

  /** Without an exponent: "1234.50", "-0.05", "1200" for 12E+2. */
  fun toPlainString(): String {
    if (scale == 0) return unscaled.toString()
    if (scale < 0) {
      if (unscaled.isZero) return "0"
      return unscaled.toString() + "0".repeat(-scale)
    }
    val digits = unscaled.abs().toString()
    val sign = if (unscaled.sign < 0) "-" else ""
    return if (digits.length > scale) {
      sign + digits.substring(0, digits.length - scale) + "." + digits.substring(digits.length - scale)
    } else {
      sign + "0." + "0".repeat(scale - digits.length) + digits
    }
  }

  /** BigDecimal.toString(): plain where it can be, otherwise scientific such as "1.2E+3" or "1E-7". */
  override fun toString(): String {
    val digits = unscaled.abs().toString()
    val adjusted = -scale.toLong() + (digits.length - 1)
    if (scale >= 0 && adjusted >= -6) return toPlainString()
    val out = StringBuilder()
    if (unscaled.sign < 0) out.append('-')
    out.append(digits[0])
    if (digits.length > 1) out.append(".").append(digits.substring(1))
    if (adjusted != 0L) {
      out.append('E')
      if (adjusted > 0) out.append('+')
      out.append(adjusted)
    }
    return out.toString()
  }

  override fun compareTo(other: Decimal): Int {
    if (unscaled.sign != other.unscaled.sign) return unscaled.sign.compareTo(other.unscaled.sign)
    return when {
      scale == other.scale -> unscaled.compareTo(other.unscaled)
      scale > other.scale -> unscaled.compareTo(other.unscaled.timesTenPow(scale - other.scale))
      else -> unscaled.timesTenPow(other.scale - scale).compareTo(other.unscaled)
    }
  }

  /** Equal value and equal scale, as BigDecimal.equals. Use compareTo for value alone. */
  override fun equals(other: Any?): Boolean = other is Decimal && scale == other.scale && unscaled == other.unscaled

  override fun hashCode(): Int = 31 * unscaled.hashCode() + scale

  operator fun plus(other: Decimal): Decimal = add(other)

  operator fun minus(other: Decimal): Decimal = subtract(other)

  operator fun times(other: Decimal): Decimal = multiply(other)

  operator fun unaryMinus(): Decimal = negate()

  companion object {
    val ZERO: Decimal = Decimal(BigInt.ZERO, 0)
    val ONE: Decimal = of(1)
    val TEN: Decimal = of(10)
    val HUNDRED: Decimal = of(100)

    /** A whole number: BigDecimal.valueOf(value). */
    fun of(value: Long): Decimal = Decimal(BigInt.of(value), 0)

    fun of(value: Int): Decimal = of(value.toLong())

    /** unscaled × 10^-scale: BigDecimal.valueOf(unscaled, scale), so of(1250, 2) is 12.50. */
    fun of(unscaled: Long, scale: Int): Decimal = Decimal(BigInt.of(unscaled), scale)

    /**
     * Reads text as `new BigDecimal(text)` does: an optional sign, digits with at most one point (at least one
     * digit), and an optional exponent such as "e5" or "E-3". No spaces or commas. Throws NumberFormatException.
     */
    fun parse(text: String): Decimal = parseOrNull(text) ?: throw NumberFormatException("Not a decimal: \"$text\"")

    /** As [parse], or null when the text isn't a decimal. */
    fun parseOrNull(text: String): Decimal? {
      var i = 0
      val n = text.length
      if (n == 0) return null
      var negative = false
      if (text[0] == '+' || text[0] == '-') {
        negative = text[0] == '-'
        i++
      }
      val digits = StringBuilder()
      var fraction = 0
      var seenPoint = false
      while (i < n) {
        val c = text[i]
        if (c in '0'..'9') {
          digits.append(c)
          if (seenPoint) fraction++
        } else if (c == '.' && !seenPoint) {
          seenPoint = true
        } else {
          break
        }
        i++
      }
      if (digits.isEmpty()) return null
      var exponent = 0L
      if (i < n) {
        if (text[i] != 'e' && text[i] != 'E') return null
        i++
        var expNegative = false
        if (i < n && (text[i] == '+' || text[i] == '-')) {
          expNegative = text[i] == '-'
          i++
        }
        if (i >= n) return null
        while (i < n) {
          val c = text[i]
          if (c !in '0'..'9') return null
          exponent = exponent * 10 + (c - '0')
          if (exponent > Int.MAX_VALUE.toLong() + 1) return null
          i++
        }
        if (expNegative) exponent = -exponent
      }
      val scale = fraction.toLong() - exponent
      if (scale < Int.MIN_VALUE || scale > Int.MAX_VALUE) return null
      return Decimal(BigInt.parseDigits(digits.toString(), negative), scale.toInt())
    }

    /**
     * The exact value of a Double, every binary digit of it: `new BigDecimal(value)`, so 0.1 is
     * 0.1000000000000000055511151231257827021181583404541015625. Throws NumberFormatException for NaN or infinity.
     */
    fun ofExactDouble(value: Double): Decimal {
      if (value.isNaN() || value.isInfinite()) throw NumberFormatException("Infinite or NaN")
      val bits = value.toRawBits()
      val negative = bits < 0
      var exponent = ((bits shr 52) and 0x7ffL).toInt()
      var significand = if (exponent == 0) (bits and ((1L shl 52) - 1)) shl 1 else (bits and ((1L shl 52) - 1)) or (1L shl 52)
      exponent -= 1075
      if (significand == 0L) return ZERO
      while (significand and 1L == 0L) {
        significand = significand shr 1
        exponent++
      }
      val signed = if (negative) -significand else significand
      var whole = BigInt.of(signed)
      return if (exponent >= 0) {
        var left = exponent
        while (left > 0) {
          val step = minOf(left, 30)
          whole = BigInt.multiplySmall(whole, 1L shl step)
          left -= step
        }
        Decimal(whole, 0)
      } else {
        // significand × 2^-k = significand × 5^k / 10^k
        var left = -exponent
        while (left > 0) {
          val step = minOf(left, 13)
          var five = 1L
          repeat(step) { five *= 5 }
          whole = BigInt.multiplySmall(whole, five)
          left -= step
        }
        Decimal(whole, -exponent)
      }
    }

    private fun checkScale(value: Long): Int {
      if (value > Int.MAX_VALUE || value < Int.MIN_VALUE) throw ArithmeticException(if (value > 0) "Underflow" else "Overflow")
      return value.toInt()
    }

    private fun saturate(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    /** Drops trailing zeros while the scale stays above [preferredScale] (and something is left above 9). */
    private fun stripZerosTo(value: BigInt, scale: Int, preferredScale: Long): Decimal {
      var q = value
      var s = scale
      val ten = BigInt.of(10)
      while (q.compareMagnitude(ten) >= 0 && s > preferredScale) {
        if (q.isOdd) break
        val (next, r) = q.divRem(ten)
        if (!r.isZero) break
        q = next
        s = checkScale(s.toLong() - 1)
      }
      return Decimal(q, s)
    }

    /** numerator / denominator (denominator > 0) as a whole number, rounded with [mode]. */
    private fun roundedQuotient(numerator: BigInt, denominator: BigInt, mode: RoundingMode): BigInt {
      val (q, r) = numerator.divRem(denominator)
      return if (r.isZero) q else roundAfter(q, r, denominator, mode)
    }

    /** The truncated quotient [q], bumped one away from zero if [mode] says so given the nonzero remainder [r]. */
    private fun roundAfter(q: BigInt, r: BigInt, denominator: BigInt, mode: RoundingMode): BigInt {
      val sign = r.sign // the quotient's sign, even when q itself is 0
      val half by lazy { (r.abs() + r.abs()).compareMagnitude(denominator) }
      val up =
        when (mode) {
          RoundingMode.UP -> true
          RoundingMode.DOWN -> false
          RoundingMode.CEILING -> sign > 0
          RoundingMode.FLOOR -> sign < 0
          RoundingMode.HALF_UP -> half >= 0
          RoundingMode.HALF_DOWN -> half > 0
          RoundingMode.HALF_EVEN -> half > 0 || (half == 0 && q.isOdd)
          RoundingMode.UNNECESSARY -> throw ArithmeticException("Rounding necessary")
        }
      return if (up) q + BigInt.of(sign.toLong()) else q
    }

    /** Compares |a| / 10^aDigits with |b| / 10^bDigits, both in [0.1, 1). */
    private fun compareNormalized(a: BigInt, aDigits: Int, b: BigInt, bDigits: Int): Int =
      if (aDigits >= bDigits) a.abs().compareTo(b.abs().timesTenPow(aDigits - bDigits))
      else a.abs().timesTenPow(bDigits - aDigits).compareTo(b.abs())
  }
}

/** This text as a [Decimal], as `new BigDecimal(this)`. Throws NumberFormatException. */
fun String.toDecimal(): Decimal = Decimal.parse(this)

/** This text as a [Decimal], or null when it isn't one. */
fun String.toDecimalOrNull(): Decimal? = Decimal.parseOrNull(this)

fun Long.toDecimal(): Decimal = Decimal.of(this)

fun Int.toDecimal(): Decimal = Decimal.of(this)
