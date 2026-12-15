package io.github.dl4p1n.waypoint.core.money

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Decimal on every platform, against values BigDecimal gives (the JVM test checks the same thing at random). */
class DecimalTest {
  private fun d(text: String) = Decimal.parse(text)

  private fun plain(expected: String, actual: Decimal) = assertEquals(expected, actual.toPlainString())

  @Test
  fun parses_like_new_BigDecimal() {
    plain("12.50", d("12.50"))
    assertEquals(2, d("12.50").scale)
    plain("-3", d("-3"))
    plain("5", d("+5"))
    plain("0.5", d(".5"))
    plain("5", d("5."))
    plain("-0.05", d("-.05"))
    plain("1000", d("1E+3"))
    assertEquals(-3, d("1E+3").scale)
    plain("0.001", d("1e-3"))
    plain("12345", d("123.45e2"))
    plain("0.50", d("000.50"))
    plain("123456789012345678901234567890.123456789", d("123456789012345678901234567890.123456789"))
    for (bad in listOf("", "-", ".", "1.2.3", " 1", "1 ", "1,000", "\$5", "1e", "1e+", "abc", "1.5f", "NaN", "--1")) {
      assertNull(Decimal.parseOrNull(bad), bad)
      assertFailsWith<NumberFormatException> { Decimal.parse(bad) }
    }
    assertEquals(d("2.5"), "2.5".toDecimal())
    assertNull("x".toDecimalOrNull())
  }

  @Test
  fun text_is_plain_or_canonical_like_BigDecimal() {
    assertEquals("1E+3", d("1E+3").toString())
    assertEquals("1.2E+3", d("12E+2").toString())
    assertEquals("1E-7", d("0.0000001").toString())
    assertEquals("0.000001", d("0.000001").toString())
    assertEquals("0E+5", d("0E+5").toString())
    assertEquals("0", d("0E+5").toPlainString())
    assertEquals("0.00", d("0.00").toString())
    assertEquals("-12.50", d("-12.50").toString())
    assertEquals("12.50", Decimal.of(1250, 2).toPlainString())
    assertEquals("-0.07", Decimal.of(-7, 2).toPlainString())
    assertEquals("9223372036854775807", Decimal.of(Long.MAX_VALUE).toString())
    assertEquals("-9223372036854775808", Decimal.of(Long.MIN_VALUE).toString())
  }

  @Test
  fun adds_subtracts_and_multiplies_exactly() {
    plain("15.5", d("12.5") + d("3"))
    plain("9.50", d("12.50") - d("3"))
    plain("-0.10", d("0.20") - d("0.30"))
    plain("37.500", d("12.50") * d("3.0"))
    assertEquals(3, (d("12.50") * d("3.0")).scale)
    plain("-4.3", -d("4.3"))
    plain("4.3", d("-4.3").abs())
    plain("0.10", d("0.05") + d("0.05"))
    plain("999999999999999999999999999998000000000000000000000000000001", d("999999999999999999999999999999") * d("999999999999999999999999999999"))
    plain("1000000000", d("999999999") + Decimal.ONE)
    plain("-999999999", d("1") - d("1000000000"))
  }

  @Test
  fun compares_by_value_but_equals_by_scale_too() {
    assertEquals(0, d("2.0").compareTo(d("2.00")))
    assertNotEquals(d("2.0"), d("2.00"))
    assertEquals(d("2.00"), Decimal.of(200, 2))
    assertTrue(d("-1") < d("0.001"))
    assertTrue(d("10") > d("9.999"))
    assertTrue(d("-10") < d("-9.999"))
    assertEquals(0, d("0").signum())
    assertEquals(-1, d("-0.01").signum())
    assertEquals(1, d("0.01").signum())
    assertEquals(0, d("-0").signum())
  }

  @Test
  fun set_scale_rounds_each_way() {
    fun s(text: String, mode: RoundingMode, scale: Int = 0) = d(text).setScale(scale, mode).toPlainString()
    assertEquals("3", s("2.5", RoundingMode.HALF_UP))
    assertEquals("-3", s("-2.5", RoundingMode.HALF_UP))
    assertEquals("2", s("2.5", RoundingMode.HALF_EVEN))
    assertEquals("4", s("3.5", RoundingMode.HALF_EVEN))
    assertEquals("-2", s("-2.5", RoundingMode.HALF_EVEN))
    assertEquals("3", s("2.51", RoundingMode.HALF_EVEN))
    assertEquals("2", s("2.5", RoundingMode.HALF_DOWN))
    assertEquals("2", s("2.99", RoundingMode.DOWN))
    assertEquals("-2", s("-2.99", RoundingMode.DOWN))
    assertEquals("3", s("2.01", RoundingMode.CEILING))
    assertEquals("-2", s("-2.99", RoundingMode.CEILING))
    assertEquals("-3", s("-2.01", RoundingMode.FLOOR))
    assertEquals("3", s("2.01", RoundingMode.UP))
    assertEquals("1", s("0.001", RoundingMode.UP))
    assertEquals("0", s("0.4", RoundingMode.HALF_UP))
    assertEquals("-1", s("-0.5", RoundingMode.HALF_UP))
    assertEquals("0", s("-0.5", RoundingMode.HALF_EVEN))
    assertEquals("0.13", s("0.125", RoundingMode.HALF_UP, 2))
    assertEquals("0.12", s("0.125", RoundingMode.HALF_EVEN, 2))
    assertEquals("12.500", s("12.5", RoundingMode.UNNECESSARY, 3))
    assertEquals("1.23E+3", d("1234").setScale(-1, RoundingMode.HALF_UP).toString())
    assertFailsWith<ArithmeticException> { d("2.5").setScale(0) }
    plain("2", d("2.0").setScale(0))
  }

  @Test
  fun divides_to_a_scale() {
    plain("0.67", d("2").divide(d("3"), 2, RoundingMode.HALF_UP))
    plain("-0.67", d("2").divide(d("-3"), 2, RoundingMode.HALF_UP))
    plain("0.66", d("2").divide(d("3"), 2, RoundingMode.DOWN))
    plain("2", d("10").divide(d("4"), 0, RoundingMode.HALF_EVEN))
    plain("3", d("10").divide(d("4"), 0, RoundingMode.HALF_UP))
    plain("2.5", d("10").divide(d("4"), 1, RoundingMode.HALF_EVEN))
    plain("3", d("10").divide(d("4"), RoundingMode.HALF_UP))
    assertFailsWith<ArithmeticException> { d("1").divide(Decimal.ZERO, 2, RoundingMode.HALF_UP) }
  }

  @Test
  fun divides_to_a_precision_as_the_budget_does() {
    val wide = MathContext(80, RoundingMode.HALF_EVEN)
    val third = d("1").divide(d("3"), wide)
    assertEquals(80, third.precision())
    assertEquals(80, third.scale)
    plain("0." + "3".repeat(80), third)
    plain("0." + "6".repeat(79) + "7", d("2").divide(d("3"), wide))
    // Exact quotients drop trailing zeros down to the preferred scale (dividend scale minus divisor scale).
    plain("0.125", d("1").divide(d("8"), wide))
    plain("25", d("100").divide(d("4"), wide))
    plain("1.000", d("1.000").divide(d("1"), wide))
    plain("100", d("10").divide(d("0.1"), wide))
    assertEquals("1.0E+2", d("10").divide(d("0.1"), wide).toString())
    plain("0.00", d("0.00").divide(d("3"), wide))
    plain("3", d("9").divide(d("3.0"), wide))
    plain("1.0", d("1.000").divide(d("1"), MathContext(2)))
    plain("0.33", d("1").divide(d("3"), MathContext(2)))
    plain("0.34", d("1").divide(d("3"), MathContext(2, RoundingMode.CEILING)))
    assertEquals("10", d("9.99").divide(d("1"), MathContext(2, RoundingMode.HALF_UP)).toPlainString())
    assertFailsWith<ArithmeticException> { d("1").divide(Decimal.ZERO, wide) }
  }

  /** BudgetText.fit, divide and multiply over Decimal: the PC's .NET decimal (28 places, 96 bits). */
  private object DotNet {
    private val max = d("79228162514264337593543950335")
    private val wide = MathContext(80, RoundingMode.HALF_EVEN)

    private fun d(text: String) = Decimal.parse(text)

    fun fit(exact: Decimal): Decimal {
      var scale = minOf(28, maxOf(exact.scale, 0))
      while (scale >= 0) {
        val rounded = exact.setScale(scale, RoundingMode.HALF_EVEN)
        if (rounded.unscaledValue().abs() <= max) return rounded
        scale--
      }
      throw ArithmeticException("Too large for a decimal: $exact")
    }

    fun divide(x: Decimal, y: Decimal): Decimal = fit(x.divide(y, wide).let { if (it.scale < 0) it.setScale(0) else it })

    fun multiply(x: Decimal, y: Decimal): Decimal = fit(x.multiply(y))
  }

  @Test
  fun the_budget_text_cases_hold() {
    // From the Android app's BudgetTextTest.
    assertEquals(d("4.3333333333333333333333333333"), DotNet.divide(Decimal.of(52), Decimal.of(12)))
    assertEquals(d("0.6666666666666666666666666667"), DotNet.divide(Decimal.of(2), Decimal.of(3)))
    assertEquals(d("6600.0000000000000000000000001"), DotNet.divide(Decimal.of(28600), DotNet.divide(Decimal.of(52), Decimal.of(12))))
    // BudgetText.percent: "P0", half away from zero.
    fun percent(share: Decimal) = share.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toPlainString() + "%"
    assertEquals("13%", percent(d("0.125")))
    assertEquals("86%", percent(d("0.86")))
    assertEquals("-5%", percent(d("-0.05")))
    // BudgetText.decOf: (decimal)someDouble, 15 significant digits.
    fun decOf(value: Double) = Decimal.ofExactDouble(value).round(MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros().let { if (it.scale < 0) it.setScale(0) else it }
    assertEquals(d("7.33333333333333"), decOf(22.0 / 3.0))
    assertEquals(d("8"), decOf(8.0))
    assertEquals(d("7.75"), decOf(7.75))
    // BudgetMath.payDownTo: what's left above a share of the limit, the share rounded down.
    fun payDownTo(balance: Long, limit: Long, share: Decimal) = maxOf(balance - DotNet.multiply(Decimal.of(limit), share).setScale(0, RoundingMode.DOWN).toLong(), 0)
    assertEquals(50000L, payDownTo(125000, 250000, d("0.30")))
    assertEquals(100000L, payDownTo(125000, 250000, d("0.10")))
    assertEquals(0L, payDownTo(1000, 250000, d("0.10")))
    // BudgetMath's weekly share of a monthly amount, rounded up to whole dollars.
    val weeksPerMonth = DotNet.divide(Decimal.of(52), Decimal.of(12))
    val perWeek = DotNet.divide(DotNet.divide(Decimal.of(28600_00), weeksPerMonth), Decimal.HUNDRED)
    assertEquals(6601L, perWeek.setScale(0, RoundingMode.CEILING).toLong())
    // PayEstimate.cents: hours × rate × take-home share, in cents, half away from zero.
    val gross = DotNet.multiply(DotNet.multiply(DotNet.multiply(d("7.5"), d("15.50")), d("0.86")), Decimal.HUNDRED)
    assertEquals(9998L, gross.setScale(0, RoundingMode.HALF_UP).toLong())
  }

  @Test
  fun work_rates_read_and_write_as_on_android() {
    // Work.storeRate / rateText / parseCents.
    assertEquals("20", Decimal.of(2000, 2).stripTrailingZeros().toPlainString())
    assertEquals("22.5", Decimal.of(2250, 2).stripTrailingZeros().toPlainString())
    assertEquals("20.00", Decimal.of(2000, 2).toPlainString())
    assertEquals(2050L, d("20.5").movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong())
    assertEquals(1251L, d("12.505").multiply(Decimal.HUNDRED).setScale(0, RoundingMode.HALF_UP).toLong())
    assertEquals(1250L, d("12.505").movePointRight(2).setScale(0, RoundingMode.HALF_EVEN).toLong())
    assertEquals(-1235L, d("-12.345").movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong())
    assertEquals("0", Decimal.ZERO.stripTrailingZeros().toPlainString())
    assertEquals(0, d("0.000").stripTrailingZeros().scale)
    assertEquals("1E+2", d("100").stripTrailingZeros().toString())
  }

  @Test
  fun point_moves_and_whole_parts() {
    plain("0.05", d("5").movePointLeft(2))
    plain("1250", d("12.50").movePointRight(2))
    plain("1200", d("12").movePointRight(2))
    assertEquals(0, d("12").movePointRight(2).scale)
    plain("12", d("1200").movePointLeft(2).setScale(0))
    assertEquals("1.2E+3", d("12").scaleByPowerOfTen(2).toString())
    assertEquals(12L, d("12.99").toLong())
    assertEquals(-12L, d("-12.99").toLong())
    assertEquals(1200L, d("12E+2").toLong())
    assertEquals(-12, d("-12.5").toInt())
    assertFailsWith<ArithmeticException> { d("9223372036854775808").toLong() }
    assertEquals(Long.MIN_VALUE, d("-9223372036854775808").toLong())
    assertEquals(0.1, d("0.1").toDouble())
    plain("1250", d("1250.00").unscaledValue().divide(Decimal.HUNDRED, MathContext(10)))
  }

  @Test
  fun exact_doubles() {
    plain("0.1000000000000000055511151231257827021181583404541015625", Decimal.ofExactDouble(0.1))
    plain("8", Decimal.ofExactDouble(8.0))
    plain("0", Decimal.ofExactDouble(-0.0))
    plain("-2.5", Decimal.ofExactDouble(-2.5))
    plain("1267650600228229401496703205376", Decimal.ofExactDouble(1267650600228229401496703205376.0))
    assertFailsWith<NumberFormatException> { Decimal.ofExactDouble(Double.NaN) }
  }
}
