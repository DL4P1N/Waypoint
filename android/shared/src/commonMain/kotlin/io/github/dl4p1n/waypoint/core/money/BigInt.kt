package io.github.dl4p1n.waypoint.core.money

/**
 * A small signed whole number of any size, just enough for [Decimal]: add, subtract, multiply, divide with a
 * remainder, compare, and decimal text. The magnitude is kept little-endian in base 10^9, with no zero limbs on top,
 * so decimal digits and powers of ten are cheap. Zero has sign 0 and no limbs.
 */
internal class BigInt private constructor(val sign: Int, private val mag: IntArray) : Comparable<BigInt> {

  val isZero: Boolean get() = sign == 0

  /** How many decimal digits the magnitude has; 1 for zero. */
  val digitCount: Int
    get() = if (mag.isEmpty()) 1 else (mag.size - 1) * 9 + digitsIn(mag[mag.size - 1])

  /** True when the magnitude is odd. */
  val isOdd: Boolean get() = mag.isNotEmpty() && (mag[0] and 1) == 1

  fun abs(): BigInt = if (sign < 0) BigInt(1, mag) else this

  fun negate(): BigInt = if (sign == 0) this else BigInt(-sign, mag)

  operator fun plus(other: BigInt): BigInt {
    if (other.sign == 0) return this
    if (sign == 0) return other
    if (sign == other.sign) return BigInt(sign, addMag(mag, other.mag))
    val cmp = compareMag(mag, other.mag)
    return when {
      cmp == 0 -> ZERO
      cmp > 0 -> BigInt(sign, subMag(mag, other.mag))
      else -> BigInt(other.sign, subMag(other.mag, mag))
    }
  }

  operator fun minus(other: BigInt): BigInt = this + other.negate()

  operator fun times(other: BigInt): BigInt =
    if (sign == 0 || other.sign == 0) ZERO else BigInt(sign * other.sign, mulMag(mag, other.mag))

  /** This times 10^[power], for power >= 0. */
  fun timesTenPow(power: Int): BigInt {
    require(power >= 0)
    if (sign == 0 || power == 0) return this
    var limbs = mag
    val whole = power / 9
    val rest = power % 9
    if (rest > 0) limbs = mulSmall(limbs, SMALL_TEN_POWERS[rest].toLong())
    if (whole > 0) limbs = IntArray(whole) + limbs
    return BigInt(sign, limbs)
  }

  /**
   * Truncating division: the quotient rounds toward zero and the remainder takes this number's sign, as Java's
   * BigInteger.divideAndRemainder does.
   */
  fun divRem(divisor: BigInt): Pair<BigInt, BigInt> {
    if (divisor.sign == 0) throw ArithmeticException("Division by zero")
    if (sign == 0) return ZERO to ZERO
    if (compareMag(mag, divisor.mag) < 0) return ZERO to this
    val (q, r) = divRemMag(mag, divisor.mag)
    return of(sign * divisor.sign, q) to of(sign, r)
  }

  override fun compareTo(other: BigInt): Int {
    if (sign != other.sign) return sign.compareTo(other.sign)
    return when (sign) {
      0 -> 0
      1 -> compareMag(mag, other.mag)
      else -> compareMag(other.mag, mag)
    }
  }

  /** Compares magnitudes, ignoring the signs. */
  fun compareMagnitude(other: BigInt): Int = compareMag(mag, other.mag)

  /** The value as a Long, or null when it doesn't fit. */
  fun toLongOrNull(): Long? {
    if (sign == 0) return 0L
    if (this < LONG_MIN || this > LONG_MAX) return null
    // Built up below zero, where Long.MIN_VALUE fits.
    var value = 0L
    for (i in mag.indices.reversed()) value = value * BASE - mag[i]
    return if (sign < 0) value else -value
  }

  override fun equals(other: Any?): Boolean = other is BigInt && sign == other.sign && mag.contentEquals(other.mag)

  override fun hashCode(): Int = 31 * sign + mag.contentHashCode()

  override fun toString(): String {
    if (sign == 0) return "0"
    val out = StringBuilder()
    if (sign < 0) out.append('-')
    out.append(mag[mag.size - 1])
    for (i in mag.size - 2 downTo 0) out.append(mag[i].toString().padStart(9, '0'))
    return out.toString()
  }

  companion object {
    private const val BASE = 1_000_000_000L
    private val SMALL_TEN_POWERS = IntArray(10).also { var p = 1; for (i in 0..9) { it[i] = p; if (i < 9) p *= 10 } }

    val ZERO = BigInt(0, IntArray(0))
    val ONE = of(1)
    private val LONG_MIN = of(Long.MIN_VALUE)
    private val LONG_MAX = of(Long.MAX_VALUE)

    fun of(value: Long): BigInt {
      if (value == 0L) return ZERO
      var u = if (value < 0) 0UL - value.toULong() else value.toULong()
      val limbs = ArrayList<Int>(3)
      while (u != 0UL) {
        limbs.add((u % BASE.toULong()).toInt())
        u /= BASE.toULong()
      }
      return BigInt(if (value < 0) -1 else 1, limbs.toIntArray())
    }

    /** 10^[power], for power >= 0. */
    fun tenPow(power: Int): BigInt = ONE.timesTenPow(power)

    /** A whole number from ASCII digits only (no sign), such as "00120". */
    fun parseDigits(digits: String, negative: Boolean = false): BigInt {
      require(digits.isNotEmpty() && digits.all { it in '0'..'9' }) { "Not digits: $digits" }
      val limbs = IntArray((digits.length + 8) / 9)
      var end = digits.length
      var i = 0
      while (end > 0) {
        val start = maxOf(0, end - 9)
        limbs[i++] = digits.substring(start, end).toInt()
        end = start
      }
      return of(if (negative) -1 else 1, limbs)
    }

    /** This magnitude times [factor], for 0 < factor < 2^33. */
    fun multiplySmall(value: BigInt, factor: Long): BigInt =
      if (value.sign == 0) ZERO else BigInt(value.sign, mulSmall(value.mag, factor))

    private fun of(sign: Int, limbs: IntArray): BigInt {
      val trimmed = trim(limbs)
      return if (trimmed.isEmpty()) ZERO else BigInt(sign, trimmed)
    }

    private fun digitsIn(limb: Int): Int {
      var n = 1
      var p = 10
      while (n < 9 && limb >= p) {
        n++
        p *= 10
      }
      return n
    }

    private fun trim(limbs: IntArray): IntArray {
      var size = limbs.size
      while (size > 0 && limbs[size - 1] == 0) size--
      return if (size == limbs.size) limbs else limbs.copyOf(size)
    }

    private fun compareMag(a: IntArray, b: IntArray): Int {
      if (a.size != b.size) return a.size.compareTo(b.size)
      for (i in a.indices.reversed()) if (a[i] != b[i]) return a[i].compareTo(b[i])
      return 0
    }

    private fun addMag(a: IntArray, b: IntArray): IntArray {
      val out = IntArray(maxOf(a.size, b.size) + 1)
      var carry = 0L
      for (i in 0 until out.size - 1) {
        val t = (if (i < a.size) a[i].toLong() else 0L) + (if (i < b.size) b[i].toLong() else 0L) + carry
        out[i] = (t % BASE).toInt()
        carry = t / BASE
      }
      out[out.size - 1] = carry.toInt()
      return trim(out)
    }

    /** a - b, for |a| >= |b|. */
    private fun subMag(a: IntArray, b: IntArray): IntArray {
      val out = IntArray(a.size)
      var borrow = 0L
      for (i in a.indices) {
        var t = a[i].toLong() - (if (i < b.size) b[i].toLong() else 0L) - borrow
        if (t < 0) {
          t += BASE
          borrow = 1
        } else {
          borrow = 0
        }
        out[i] = t.toInt()
      }
      return trim(out)
    }

    private fun mulMag(a: IntArray, b: IntArray): IntArray {
      val out = LongArray(a.size + b.size)
      for (i in a.indices) {
        var carry = 0L
        val ai = a[i].toLong()
        if (ai == 0L) continue
        for (j in b.indices) {
          val t = out[i + j] + ai * b[j] + carry
          out[i + j] = t % BASE
          carry = t / BASE
        }
        var k = i + b.size
        while (carry != 0L) {
          val t = out[k] + carry
          out[k] = t % BASE
          carry = t / BASE
          k++
        }
      }
      return trim(IntArray(out.size) { out[it].toInt() })
    }

    private fun mulSmall(a: IntArray, factor: Long): IntArray {
      val out = IntArray(a.size + 2)
      var carry = 0L
      for (i in a.indices) {
        val t = a[i] * factor + carry
        out[i] = (t % BASE).toInt()
        carry = t / BASE
      }
      var k = a.size
      while (carry != 0L) {
        out[k++] = (carry % BASE).toInt()
        carry /= BASE
      }
      return trim(out)
    }

    /** Long division of magnitudes, for |a| >= |b| > 0: (quotient, remainder). */
    private fun divRemMag(a: IntArray, b: IntArray): Pair<IntArray, IntArray> {
      if (b.size == 1) {
        val d = b[0].toLong()
        val q = IntArray(a.size)
        var r = 0L
        for (i in a.indices.reversed()) {
          val cur = r * BASE + a[i]
          q[i] = (cur / d).toInt()
          r = cur % d
        }
        return q to (if (r == 0L) IntArray(0) else intArrayOf(r.toInt()))
      }
      val q = IntArray(a.size)
      var rem = IntArray(0)
      // A guess at each quotient limb from the top two limbs of the remainder and the top limb of the divisor,
      // narrowed by a binary search, keeps this simple and exact.
      for (i in a.indices.reversed()) {
        rem = trim(intArrayOf(a[i]) + rem)
        if (compareMag(rem, b) < 0) continue
        var lo = 0L
        var hi = BASE - 1
        // Bounds from the leading limbs: the true limb lies between these.
        val top = b[b.size - 1].toLong()
        val remTop = leading(rem, b.size)
        hi = minOf(hi, remTop / top)
        lo = maxOf(lo, remTop / (top + 1) - 1).coerceAtLeast(0)
        while (lo < hi) {
          val mid = (lo + hi + 1) / 2
          if (compareMag(mulSmall(b, mid), rem) <= 0) lo = mid else hi = mid - 1
        }
        q[i] = lo.toInt()
        if (lo > 0) rem = subMag(rem, mulSmall(b, lo))
      }
      return q to rem
    }

    /** The remainder's limbs at and above the divisor's top limb position, as a Long (at most two limbs). */
    private fun leading(rem: IntArray, divisorSize: Int): Long {
      var value = 0L
      for (i in rem.size - 1 downTo divisorSize - 1) value = value * BASE + rem[i]
      return value
    }
  }
}
