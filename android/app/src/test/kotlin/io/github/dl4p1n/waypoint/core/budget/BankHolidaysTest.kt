package io.github.dl4p1n.waypoint.core.budget

import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Direct cases for the bank holidays behind the PC's PayScheduleTests.cs payday moves. */
class BankHolidaysTest {
  private fun holiday(year: Int, month: Int, day: Int) = BankHolidays.isHoliday(LocalDate.of(year, month, day))

  @Test
  fun the_fixed_holidays_are_holidays_on_a_weekday() {
    assertTrue(holiday(2026, 1, 1))
    assertTrue(holiday(2026, 6, 19))
    assertTrue(holiday(2026, 11, 11))
    assertTrue(holiday(2026, 12, 25))
  }

  @Test
  fun the_floating_holidays_fall_on_their_weekday() {
    assertTrue(holiday(2026, 1, 19))
    assertTrue(holiday(2026, 2, 16))
    assertTrue(holiday(2026, 5, 25))
    assertTrue(holiday(2026, 9, 7))
    assertTrue(holiday(2026, 10, 12))
    assertTrue(holiday(2026, 11, 26))
  }

  @Test
  fun the_days_around_a_floating_holiday_are_not() {
    assertFalse(holiday(2026, 1, 12))
    assertFalse(holiday(2026, 5, 18))
    assertFalse(holiday(2026, 9, 14))
    assertFalse(holiday(2026, 11, 19))
  }

  @Test
  fun a_holiday_on_a_sunday_is_observed_on_monday() {
    // July 4, 2027 is a Sunday.
    assertFalse(holiday(2027, 7, 4))
    assertTrue(holiday(2027, 7, 5))
  }

  @Test
  fun a_holiday_on_a_saturday_is_not_moved() {
    // July 4, 2026 is a Saturday.
    assertTrue(holiday(2026, 7, 4))
    assertFalse(holiday(2026, 7, 3))
    assertFalse(holiday(2026, 7, 6))
  }

  @Test
  fun an_ordinary_day_is_not_a_holiday() {
    assertFalse(holiday(2026, 11, 10))
    assertFalse(holiday(2026, 12, 24))
  }
}
