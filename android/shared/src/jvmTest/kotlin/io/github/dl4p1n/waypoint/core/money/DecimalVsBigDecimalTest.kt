package io.github.dl4p1n.waypoint.core.money

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext as JMathContext
import java.math.RoundingMode as JRoundingMode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Decimal against java.math.BigDecimal over many random values: the same text (so the same digits and scale) for
 * every operation and rounding mode the budget and work code use, and the rest of RoundingMode besides.
 */
class DecimalVsBigDecimalTest {
  private val random = Random(20261215)
  private val runs = 4000

  private val modes = RoundingMode.entries.filter { it != RoundingMode.UNNECESSARY }

  private fun j(mode: RoundingMode): JRoundingMode = JRoundingMode.valueOf(mode.name)

  /** Random decimal text: money-like most of the time, sometimes long, sometimes with an exponent. */
  private fun randomText(): String {
    val sign = when (random.nextInt(4)) { 0 -> "-"; 1 -> "+"; else -> "" }
    val shape = random.nextInt(10)
    val intDigits = when {
      shape < 5 -> random.nextInt(1, 7)
      shape < 8 -> random.nextInt(1, 20)
      else -> random.nextInt(1, 45)
    }
    val whole = buildString { repeat(intDigits) { append(random.nextInt(10)) } }
    val fracDigits = when (random.nextInt(5)) { 0 -> 0; 1 -> 2; 2 -> random.nextInt(0, 4); 3 -> random.nextInt(0, 15); else -> random.nextInt(0, 40) }
    val fraction = buildString { repeat(fracDigits) { append(random.nextInt(10)) } }
    // Many trailing and leading zeros, as money has.
    val body = when (random.nextInt(6)) {
      0 -> whole + "." + fraction + "000"
      1 -> "0." + "0".repeat(random.nextInt(0, 8)) + fraction.ifEmpty { "1" }
      2 -> whole + "0".repeat(random.nextInt(1, 6))
      else -> if (fracDigits == 0) whole else "$whole.$fraction"
    }
    val exponent = if (random.nextInt(8) == 0) "E" + (random.nextInt(-12, 12)) else ""
    return sign + body + exponent
  }

  private fun pair(): Pair<Decimal, BigDecimal> {
    val text = randomText()
    return Decimal.parse(text) to BigDecimal(text)
  }

  private fun nonZeroPair(): Pair<Decimal, BigDecimal> {
    while (true) {
      val p = pair()
      if (p.second.signum() != 0) return p
    }
  }

  private fun same(expected: BigDecimal, actual: Decimal, context: String) {
    if (expected.toString() != actual.toString() || expected.scale() != actual.scale || expected.toPlainString() != actual.toPlainString()) {
      fail("$context: expected ${expected.toPlainString()} (scale ${expected.scale()}, \"$expected\") but was ${actual.toPlainString()} (scale ${actual.scale}, \"$actual\")")
    }
  }

  /** Runs both, and checks they throw ArithmeticException alike or agree. */
  private fun check(context: String, expected: () -> BigDecimal, actual: () -> Decimal) {
    val e = runCatching(expected)
    val a = runCatching(actual)
    if (e.isFailure || a.isFailure) {
      if (e.exceptionOrNull() is ArithmeticException && a.exceptionOrNull() is ArithmeticException) return
      fail("$context: expected ${e.exceptionOrNull() ?: e.getOrNull()} but was ${a.exceptionOrNull() ?: a.getOrNull()}")
    }
    same(e.getOrThrow(), a.getOrThrow(), context)
  }

  @Test
  fun parsing_and_text_match() {
    repeat(runs) {
      val text = randomText()
      same(BigDecimal(text), Decimal.parse(text), "parse $text")
    }
    for (text in listOf("0", "-0", "0.00", "+5", ".5", "5.", "-.05", "1E+3", "1e-3", "0E+5", "0E-5", "-0.0000001", "0.000001", "123.4500e2", "1.0E-10")) {
      same(BigDecimal(text), Decimal.parse(text), "parse $text")
    }
  }

  @Test
  fun add_subtract_multiply_negate_abs_match() {
    repeat(runs) {
      val (a, ja) = pair()
      val (b, jb) = pair()
      same(ja.add(jb), a.add(b), "$ja + $jb")
      same(ja.subtract(jb), a.subtract(b), "$ja - $jb")
      same(ja.multiply(jb), a.multiply(b), "$ja * $jb")
      same(ja.negate(), a.negate(), "-$ja")
      same(ja.abs(), a.abs(), "|$ja|")
      assertEquals(ja.signum(), a.signum(), "signum $ja")
      assertEquals(ja.compareTo(jb), a.compareTo(b), "$ja <=> $jb")
      assertEquals(ja.precision(), a.precision(), "precision $ja")
      assertEquals(ja == jb, a == b, "$ja == $jb")
    }
  }

  @Test
  fun set_scale_matches_for_every_mode() {
    repeat(runs) {
      val (a, ja) = pair()
      val scale = random.nextInt(-3, 8)
      for (mode in RoundingMode.entries) check("$ja setScale($scale, $mode)", { ja.setScale(scale, j(mode)) }, { a.setScale(scale, mode) })
    }
    // Halves exactly, both signs, odd and even neighbours.
    for (text in listOf("0.5", "1.5", "2.5", "-0.5", "-1.5", "-2.5", "0.125", "-0.125", "0.135", "12.345", "-12.355", "0.004999", "0.005")) {
      val a = Decimal.parse(text)
      val ja = BigDecimal(text)
      for (scale in 0..2) for (mode in modes) same(ja.setScale(scale, j(mode)), a.setScale(scale, mode), "$text setScale($scale, $mode)")
    }
  }

  @Test
  fun divide_to_a_scale_matches_for_every_mode() {
    repeat(runs) {
      val (a, ja) = pair()
      val (b, jb) = nonZeroPair()
      val scale = random.nextInt(-2, 30)
      for (mode in modes) same(ja.divide(jb, scale, j(mode)), a.divide(b, scale, mode), "$ja / $jb to $scale, $mode")
    }
  }

  @Test
  fun divide_to_a_precision_matches() {
    // 80 digits, half to even, is what the budget's .NET decimal division uses; the others check the general rule.
    val contexts = listOf(80 to RoundingMode.HALF_EVEN, 34 to RoundingMode.HALF_EVEN, 20 to RoundingMode.HALF_UP, 18 to RoundingMode.DOWN, 7 to RoundingMode.CEILING, 1 to RoundingMode.HALF_EVEN, 3 to RoundingMode.UP)
    repeat(runs) {
      val (a, ja) = pair()
      val (b, jb) = nonZeroPair()
      for ((precision, mode) in contexts) {
        same(ja.divide(jb, JMathContext(precision, j(mode))), a.divide(b, MathContext(precision, mode)), "$ja / $jb at $precision, $mode")
      }
    }
    // Exact quotients keep their trailing zeros only down to the preferred scale; the budget's own cases.
    val cases = listOf("52" to "12", "2" to "3", "1" to "8", "100" to "4", "1.000" to "1", "10" to "0.1", "28600" to "4.3333333333333333333333333333", "0" to "7.5", "0.00" to "3", "9" to "3.0", "999" to "0.999", "1" to "3.00")
    for ((x, y) in cases) for ((precision, mode) in contexts) {
      same(BigDecimal(x).divide(BigDecimal(y), JMathContext(precision, j(mode))), Decimal.parse(x).divide(Decimal.parse(y), MathContext(precision, mode)), "$x / $y at $precision")
    }
  }

  @Test
  fun round_and_point_moves_match() {
    repeat(runs) {
      val (a, ja) = pair()
      val precision = random.nextInt(1, 30)
      val mode = modes[random.nextInt(modes.size)]
      same(ja.round(JMathContext(precision, j(mode))), a.round(MathContext(precision, mode)), "$ja round $precision $mode")
      val n = random.nextInt(-6, 7)
      same(ja.movePointLeft(n), a.movePointLeft(n), "$ja movePointLeft $n")
      same(ja.movePointRight(n), a.movePointRight(n), "$ja movePointRight $n")
      same(ja.scaleByPowerOfTen(n), a.scaleByPowerOfTen(n), "$ja scaleByPowerOfTen $n")
      same(ja.stripTrailingZeros(), a.stripTrailingZeros(), "$ja stripTrailingZeros")
      same(ja.unscaledValue().toBigDecimal(), a.unscaledValue(), "$ja unscaledValue")
    }
  }

  @Test
  fun whole_values_match() {
    repeat(runs) {
      val (a, ja) = pair()
      val whole = ja.toBigInteger()
      if (whole.bitLength() < 64) assertEquals(ja.toLong(), a.toLong(), "$ja toLong") else check("toLong", { throw ArithmeticException() }, { Decimal.of(a.toLong()) })
      if (whole.bitLength() < 32) assertEquals(ja.toInt(), a.toInt(), "$ja toInt")
      assertEquals(ja.toDouble(), a.toDouble(), "$ja toDouble")
    }
    for (value in listOf(0L, 1L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 1_000_000_000L, -999_999_999L, 1_000_000_000_000_000_000L)) {
      same(BigDecimal.valueOf(value), Decimal.of(value), "valueOf $value")
      assertEquals(value, Decimal.of(value).toLong())
      for (scale in listOf(-2, 0, 2, 9, 20)) same(BigDecimal.valueOf(value, scale), Decimal.of(value, scale), "valueOf($value, $scale)")
    }
  }

  @Test
  fun exact_doubles_match() {
    val doubles = listOf(0.0, -0.0, 0.1, 22.0 / 3.0, 8.0, 1e300, -1e-300, Double.MIN_VALUE, Double.MAX_VALUE, 7.75, 0.3333333333333333, 1234567.891)
    for (d in doubles) same(BigDecimal(d), Decimal.ofExactDouble(d), "double $d")
    repeat(runs) {
      val d = when (random.nextInt(3)) {
        0 -> Double.fromBits(random.nextLong())
        1 -> random.nextDouble(-1e6, 1e6)
        else -> random.nextInt(0, 2_000_000) / 3_600.0
      }
      if (d.isNaN() || d.isInfinite()) return@repeat
      same(BigDecimal(d), Decimal.ofExactDouble(d), "double $d")
      // The budget's (decimal)someDouble: 15 significant digits, half to even, no trailing zeros.
      val mc = JMathContext(15, JRoundingMode.HALF_EVEN)
      same(BigDecimal(d).round(mc).stripTrailingZeros(), Decimal.ofExactDouble(d).round(MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros(), "decOf $d")
    }
  }

  @Test
  fun budget_dot_net_decimal_division_matches() {
    // BudgetText.fit / divide / multiply, written both ways.
    val max = BigInteger("79228162514264337593543950335")
    val dMax = Decimal.parse(max.toString())
    fun jFit(exact: BigDecimal): BigDecimal {
      var scale = minOf(28, maxOf(exact.scale(), 0))
      while (scale >= 0) {
        val r = exact.setScale(scale, JRoundingMode.HALF_EVEN)
        if (r.unscaledValue().abs() <= max) return r
        scale--
      }
      throw ArithmeticException()
    }
    fun dFit(exact: Decimal): Decimal {
      var scale = minOf(28, maxOf(exact.scale, 0))
      while (scale >= 0) {
        val r = exact.setScale(scale, RoundingMode.HALF_EVEN)
        if (r.unscaledValue().abs() <= dMax) return r
        scale--
      }
      throw ArithmeticException()
    }
    val wide = JMathContext(80, JRoundingMode.HALF_EVEN)
    val dWide = MathContext(80, RoundingMode.HALF_EVEN)
    fun jDiv(x: BigDecimal, y: BigDecimal) = jFit(x.divide(y, wide).let { if (it.scale() < 0) it.setScale(0) else it })
    fun dDiv(x: Decimal, y: Decimal) = dFit(x.divide(y, dWide).let { if (it.scale < 0) it.setScale(0) else it })
    repeat(runs) {
      val x = random.nextLong(-10_000_000, 10_000_000)
      val y = random.nextLong(1, 1_000_000) * (if (random.nextBoolean()) 1 else -1)
      val jq = jDiv(BigDecimal.valueOf(x), BigDecimal.valueOf(y))
      val dq = dDiv(Decimal.of(x), Decimal.of(y))
      same(jq, dq, "$x / $y")
      val (m, jm) = pair()
      check("fit($jq * $jm)", { jFit(jq.multiply(jm)) }, { dFit(dq.multiply(m)) })
      check("$jm / $jq", { jDiv(jm, jq) }, { dDiv(m, dq) })
    }
  }
}
