package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** The .NET behaviours the budget's wording rests on, checked against what the PC really gives. */
class BudgetTextTest {
  @Test
  fun money_is_written_as_the_pc_writes_it() {
    assertEquals("\$0.00", BudgetText.money(0))
    assertEquals("\$1,234.56", BudgetText.money(123456))
    assertEquals("\$1,000,000.05", BudgetText.money(100000005))
    assertEquals("-\$12.50", BudgetText.money(-1250))
  }

  @Test
  fun whole_dollars_round_half_away_from_zero() {
    assertEquals("\$979", BudgetText.wholeDollars(97911))
    assertEquals("\$1,001", BudgetText.wholeDollars(100050))
    assertEquals("\$1,000", BudgetText.wholeDollars(100049))
  }

  @Test
  fun dates_use_the_invariant_names() {
    val date = LocalDate(2026, 9, 25)
    assertEquals("Sep 25", BudgetText.short(date))
    assertEquals("September 2026", BudgetText.monthYear(date))
    assertEquals("Fri, Sep 25", BudgetText.dayAndDate(date))
    assertEquals("Sep 25, 12:05 AM", BudgetText.shortWithTime(LocalDateTime(2026, 9, 25, 0, 5)))
    assertEquals("Sep 25, 1:30 PM", BudgetText.shortWithTime(LocalDateTime(2026, 9, 25, 13, 30)))
  }

  @Test
  fun a_share_reads_as_en_us_percent_rounded_half_away_from_zero() {
    assertEquals("13%", BudgetText.percent(Decimal.parse("0.125")))
    assertEquals("86%", BudgetText.percent(Decimal.parse("0.86")))
    assertEquals("-5%", BudgetText.percent(Decimal.parse("-0.05")))
  }

  @Test
  fun decimal_division_keeps_as_many_digits_as_a_dotnet_decimal() {
    assertEquals(Decimal.parse("4.3333333333333333333333333333"), BudgetText.divide(Decimal.of(52), Decimal.of(12)))
    assertEquals(Decimal.parse("0.6666666666666666666666666667"), BudgetText.divide(Decimal.of(2), Decimal.of(3)))
    // The PC's 28600 / (52 / 12) lands a hair past 6600.
    assertEquals(Decimal.parse("6600.0000000000000000000000001"), BudgetText.divide(Decimal.of(28600), BudgetText.divide(Decimal.of(52), Decimal.of(12))))
  }

  @Test
  fun hours_from_a_double_keep_fifteen_digits() {
    assertEquals(Decimal.parse("7.33333333333333"), BudgetText.decOf(22.0 / 3.0))
    assertEquals(Decimal.parse("8"), BudgetText.decOf(8.0))
  }

  @Test
  fun title_case_follows_dotnet_word_rules() {
    // The same text the PC's TextInfo.ToTitleCase gives.
    assertEquals("7Eleven A1b O'neil's  X-Ray Jim's", BudgetText.titleCase("7eleven a1b o'neil's  x-ray jim's"))
  }

  @Test
  fun numbers_parse_the_way_the_pc_reads_its_preferences() {
    assertEquals(Decimal.parse("1234.5"), BudgetText.parseDecimal(" 1,234.5 "))
    assertNull(BudgetText.parseDecimal("lots"))
    assertEquals(-5L, BudgetText.parseLong(" -5 "))
    assertNull(BudgetText.parseLong("5.5"))
    assertEquals(72, BudgetText.parseInt("+72"))
  }

  @Test
  fun a_moment_with_an_offset_is_read_as_wall_time_in_the_zone() {
    val zone = TimeZone.of("America/Denver")
    assertEquals(LocalDateTime(2026, 12, 8, 8, 15), BudgetText.wallTime("2026-12-08T09:15:00.0000000-06:00", zone))
    assertEquals(LocalDateTime(2026, 12, 8, 9, 15), BudgetText.wallTime("2026-12-08T09:15:00", zone))
    assertNull(BudgetText.wallTime("soon", zone))
  }
}
