package io.github.dl4p1n.waypoint.evening

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/** The shared Work's money words, character for character against what the Android app's Work says (java.math and String.format). */
class WorkMoneyVsFormatTest {
  private val cents = listOf(0L, 1, 5, 99, 100, 1_550, 99_999, 100_000, 123_450, 1_234_567_890, -1, -123_450, Long.MAX_VALUE / 1000)

  @Test
  fun money_matches_the_android_format() {
    for (c in cents) assertEquals("$" + String.format(Locale.US, "%,.2f", BigDecimal.valueOf(c, 2)), Work.money(c), "cents $c")
  }

  @Test
  fun stored_and_typed_rates_match_the_android_reading() {
    for (c in cents.filter { it >= 0 }) {
      assertEquals(BigDecimal.valueOf(c, 2).stripTrailingZeros().toPlainString(), Work.storeRate(c))
      assertEquals(BigDecimal.valueOf(c, 2).toPlainString(), Work.rateText(c))
    }
    for (text in listOf("20", "22.5", "22.505", "0.004", "1e2", "+5", "7.", ".5", "abc", "-3", " 15.50 ")) {
      val android = text.trim().toBigDecimalOrNull()?.takeIf { it.signum() > 0 }?.multiply(BigDecimal(100))?.setScale(0, RoundingMode.HALF_UP)?.toLong()
      assertEquals(android, Work.readRate(text), "rate \"$text\"")
    }
  }
}
