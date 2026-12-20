package io.github.dl4p1n.waypoint.core.calendar

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A typed item that stands in for a calendar event follows it to a new date, with Undo (plan 2.5), and To do's quiet
 * line when the calendars have nothing in the next 7 days. Made-up titles and calendars.
 */
class CalendarFollowTest {
  private val today = LocalDate.of(2026, 12, 14) // a Monday

  private fun item(id: Long, due: LocalDate?, done: Boolean = false, canceled: Boolean = false, recurring: Boolean = false) =
    FollowItemState(id, "Made-up paper $id", due, done, canceled, recurring)

  private fun change(itemId: Long, from: LocalDate, to: LocalDate) = DateChange(itemId, "Made-up school", from, to)

  @Test
  fun an_open_item_on_the_old_date_follows_the_event() {
    val from = today.plusDays(2)
    val to = today.plusDays(4)
    val follows = CalendarFollow.follows(listOf(change(1, from, to)), mapOf(1L to item(1, from)))
    assertEquals(listOf(FollowedItem(1, "Made-up paper 1", from, to, "Made-up school")), follows)
  }

  @Test
  fun an_item_the_user_moved_or_closed_or_that_repeats_stays() {
    val from = today.plusDays(2)
    val to = today.plusDays(4)
    val items =
      mapOf(
        1L to item(1, from.plusDays(1)),
        2L to item(2, from, done = true),
        3L to item(3, from, canceled = true),
        4L to item(4, from, recurring = true),
      )
    val changes = (1L..5L).map { change(it, from, to) }
    assertTrue(CalendarFollow.follows(changes, items).isEmpty())
  }

  @Test
  fun an_item_follows_once_even_when_two_events_moved() {
    val from = today.plusDays(2)
    val follows = CalendarFollow.follows(listOf(change(1, from, today.plusDays(3)), change(1, from, today.plusDays(5))), mapOf(1L to item(1, from)))
    assertEquals(1, follows.size)
  }

  @Test
  fun the_day_reads_as_today_tomorrow_a_weekday_or_a_date() {
    assertEquals("today", CalendarFollow.day(today, today))
    assertEquals("tomorrow", CalendarFollow.day(today.plusDays(1), today))
    assertEquals("Friday", CalendarFollow.day(today.plusDays(4), today))
    assertEquals("Sunday", CalendarFollow.day(today.plusDays(6), today))
    assertEquals("Mon, Dec 21", CalendarFollow.day(today.plusDays(7), today))
    assertEquals("Fri, Dec 11", CalendarFollow.day(today.minusDays(3), today))
  }

  @Test
  fun the_bar_says_what_moved() {
    val one = FollowedItem(1, "Paper 2", today, today.plusDays(4), "Made-up school")
    assertEquals("Moved Paper 2 to Friday, as Made-up school says.", CalendarFollow.message(listOf(one), today))
    val two = one.copy(itemId = 2, title = "Quiz 1")
    assertEquals("Moved 2 items to new days, as your calendars say.", CalendarFollow.message(listOf(one, two), today))
  }

  @Test
  fun the_quiet_line_shows_only_with_a_read_calendar_and_nothing_in_the_next_7_days() {
    assertEquals("Nothing from your calendars in the next 7 days.", CalendarFollow.NOTHING_AHEAD)
    // No calendar read on this phone: nothing said.
    assertFalse(CalendarFollow.quietWeek(readCalendars = 0, spans = emptyList(), today = today))
    assertTrue(CalendarFollow.quietWeek(readCalendars = 1, spans = emptyList(), today = today))
    // Something on day 7 (today + 6) counts; day 8 doesn't.
    assertFalse(CalendarFollow.quietWeek(1, listOf(today.plusDays(6) to null), today))
    assertTrue(CalendarFollow.quietWeek(1, listOf(today.plusDays(7) to null), today))
    // A trip that started before today and runs into it counts; one whose last day was yesterday doesn't. The end is the
    // day after the last one.
    assertFalse(CalendarFollow.quietWeek(1, listOf(today.minusDays(2) to today.plusDays(1)), today))
    assertTrue(CalendarFollow.quietWeek(1, listOf(today.minusDays(2) to today), today))
    assertFalse(CalendarFollow.quietWeek(1, listOf(today to today), today))
  }
}
