package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** The repeat rules, shared by both phones, on the JVM and the iPhone simulator. */
class RecurrenceTest {
  private val day = LocalDate(2026, 11, 1)

  @Test
  fun labels_say_how_often() {
    assertEquals("Every day", Recurrence(RecurrenceUnit.Day).label)
    assertEquals("Every week", Recurrence(RecurrenceUnit.Week).label)
    assertEquals("Every 2 weeks", Recurrence(RecurrenceUnit.Week, 2).label)
    assertEquals("Every 3 months", Recurrence(RecurrenceUnit.Month, 3, 5).label)
  }

  @Test
  fun stores_and_reads_back_in_the_pc_form() {
    assertEquals("Month/1/31", Recurrence(RecurrenceUnit.Month, 1, 31).format())
    assertEquals("Week/2/", Recurrence(RecurrenceUnit.Week, 2).format())
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 31), Recurrence.parse("Month/1/31"))
    assertEquals(Recurrence(RecurrenceUnit.Week, 2), Recurrence.parse("Week/2/"))
    assertNull(Recurrence.parse(null))
  }

  @Test
  fun steps_by_days_and_weeks() {
    assertEquals(day.plusDays(1), Recurrence(RecurrenceUnit.Day).next(day, day))
    assertEquals(day.plusDays(3), Recurrence(RecurrenceUnit.Day, 3).next(day, day))
    assertEquals(day.plusDays(7), Recurrence(RecurrenceUnit.Week).next(day, day))
    assertEquals(day.plusDays(14), Recurrence(RecurrenceUnit.Week, 2).next(day, day))
  }

  @Test
  fun missed_ones_do_not_pile_up() {
    val longAgo = day.minusDays(10)

    assertEquals(day.plusDays(1), Recurrence(RecurrenceUnit.Day).next(longAgo, day))
    assertEquals(LocalDate(2026, 11, 3), Recurrence(RecurrenceUnit.Week).next(LocalDate(2026, 10, 20), day))
  }

  @Test
  fun the_31st_does_not_drift_after_a_short_month() {
    val monthly = Recurrence(RecurrenceUnit.Month, 1, 31)
    val jan31 = LocalDate(2027, 1, 31)

    val feb = monthly.next(jan31, jan31)
    val march = monthly.next(feb, feb)

    assertEquals(LocalDate(2027, 2, 28), feb)
    assertEquals(LocalDate(2027, 3, 31), march)
  }

  @Test
  fun a_leap_february_keeps_its_29th() {
    val monthly = Recurrence(RecurrenceUnit.Month, 1, 30)

    assertEquals(LocalDate(2028, 2, 29), monthly.next(LocalDate(2028, 1, 30), LocalDate(2028, 1, 30)))
  }

  @Test
  fun an_interval_below_one_counts_as_one() {
    assertEquals(day.plusDays(1), Recurrence(RecurrenceUnit.Day, 0).next(day, day))
  }

  @Test
  fun starting_on_keeps_the_day_of_the_month_only_for_months() {
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 31), Recurrence.startingOn(RecurrenceUnit.Month, 1, LocalDate(2026, 12, 31)))
    assertEquals(Recurrence(RecurrenceUnit.Week, 1), Recurrence.startingOn(RecurrenceUnit.Week, 0, day))
  }

  @Test
  fun a_schedule_knows_which_days_it_comes_on() {
    val wednesday = LocalDate(2026, 12, 9)
    val everyOther = Recurrence(RecurrenceUnit.Day, 2)
    assertTrue(everyOther.falls(wednesday, wednesday.minusDays(2)))
    assertFalse(everyOther.falls(wednesday, wednesday.minusDays(1)))
    assertTrue(everyOther.falls(wednesday, wednesday.plusDays(4)))
    assertTrue(Recurrence(RecurrenceUnit.Day).falls(wednesday, wednesday.minusDays(1)))

    val weekly = Recurrence(RecurrenceUnit.Week)
    assertTrue(weekly.falls(wednesday, wednesday.minusDays(7)))
    assertFalse(weekly.falls(wednesday, wednesday.minusDays(3)))
    assertFalse(Recurrence(RecurrenceUnit.Week, 2).falls(wednesday, wednesday.minusDays(7)))
    assertTrue(Recurrence(RecurrenceUnit.Week, 2).falls(wednesday, wednesday.minusDays(14)))

    // The 31st of each month comes on the last day of a shorter one.
    val monthEnd = Recurrence(RecurrenceUnit.Month, 1, 31)
    assertTrue(monthEnd.falls(LocalDate(2027, 1, 31), LocalDate(2026, 11, 30)))
    assertFalse(monthEnd.falls(LocalDate(2027, 1, 31), LocalDate(2026, 11, 29)))
    assertTrue(monthEnd.falls(LocalDate(2027, 1, 31), LocalDate(2026, 12, 31)))
    val quarterly = Recurrence(RecurrenceUnit.Month, 3, 15)
    assertTrue(quarterly.falls(LocalDate(2027, 1, 15), LocalDate(2026, 10, 15)))
    assertFalse(quarterly.falls(LocalDate(2027, 1, 15), LocalDate(2026, 12, 15)))
  }
}
