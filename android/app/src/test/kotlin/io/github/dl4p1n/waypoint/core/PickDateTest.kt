package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.todo.Reschedule
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickDateTest {
  private val tuesday = LocalDate.of(2026, 12, 8)

  @Test
  fun quick_days_are_today_tomorrow_the_coming_saturday_and_next_monday() {
    assertEquals(
      listOf("Today" to tuesday, "Tomorrow" to tuesday.plusDays(1), "This weekend" to LocalDate.of(2026, 12, 12), "Next week" to LocalDate.of(2026, 12, 14)),
      PickDate.quickDates(tuesday),
    )
  }

  @Test
  fun on_a_weekend_this_weekend_is_today_and_next_week_is_the_next_monday() {
    val sunday = LocalDate.of(2026, 12, 13)
    assertEquals(sunday, PickDate.quickDates(sunday)[2].second)
    assertEquals(LocalDate.of(2026, 12, 14), PickDate.quickDates(sunday)[3].second)
    val monday = LocalDate.of(2026, 12, 14)
    assertEquals(LocalDate.of(2026, 12, 21), PickDate.quickDates(monday)[3].second)
  }

  @Test
  fun the_month_is_six_weeks_from_the_sunday_before_it_starts() {
    val grid = PickDate.monthGrid(YearMonth.of(2026, 12))
    assertEquals(42, grid.size)
    assertEquals(LocalDate.of(2026, 11, 29), grid.first())
    assertEquals(DayOfWeek.SUNDAY, grid.first().dayOfWeek)
    assertTrue(LocalDate.of(2026, 12, 31) in grid)
    assertEquals("December 2026", PickDate.monthLabel(YearMonth.of(2026, 12)))
  }

  @Test
  fun a_month_starting_on_sunday_starts_on_its_first() {
    assertEquals(LocalDate.of(2026, 11, 1), PickDate.monthGrid(YearMonth.of(2026, 11)).first())
  }

  @Test
  fun the_time_box_reads_the_pcs_ways_of_writing_a_time() {
    assertEquals(LocalTime.of(17, 30), PickDate.readTime("5:30 PM").time)
    assertEquals(LocalTime.of(17, 30), PickDate.readTime("5:30pm").time)
    assertEquals(LocalTime.of(17, 0), PickDate.readTime("5 pm").time)
    assertEquals(LocalTime.of(9, 0), PickDate.readTime("9am").time)
    assertEquals(LocalTime.of(17, 30), PickDate.readTime("17:30").time)
  }

  @Test
  fun a_blank_time_is_no_time_and_a_bad_one_is_a_problem() {
    assertTrue(PickDate.readTime("  ").ok)
    assertNull(PickDate.readTime("").time)
    assertFalse(PickDate.readTime("half past").ok)
    assertEquals("Try a time like 5:30 PM.", PickDate.TIME_PROBLEM)
    assertEquals("5:30 PM", PickDate.showTime(LocalTime.of(17, 30)))
  }
}

class RescheduleTest {
  private val day = LocalDate.of(2026, 12, 8)

  @Test
  fun a_move_without_a_time_keeps_the_time() {
    val item = Item(1, ItemKind.Task, "Errand", day, LocalTime.of(9, 0))
    assertEquals(item.copy(dueDate = day.plusDays(2)), Reschedule.moved(item, day.plusDays(2), null))
  }

  @Test
  fun a_picked_time_moves_an_event_and_keeps_its_length() {
    val event = Item(1, ItemKind.Event, "Made up club", day, LocalTime.of(14, 0), LocalTime.of(15, 30))
    val moved = Reschedule.moved(event, day.plusDays(1), LocalTime.of(17, 0))
    assertEquals(LocalTime.of(17, 0), moved.dueTime)
    assertEquals(LocalTime.of(18, 30), moved.endTime)
  }

  @Test
  fun a_repeating_item_keeps_its_usual_time() {
    val weekly = Item(1, ItemKind.Reminder, "Call home", day, LocalTime.of(18, 0), recurrence = Recurrence(RecurrenceUnit.Week))
    assertFalse(Reschedule.asksForTime(weekly))
    assertEquals(LocalTime.of(18, 0), Reschedule.moved(weekly, day.plusDays(1), LocalTime.of(7, 0)).dueTime)
  }
}
