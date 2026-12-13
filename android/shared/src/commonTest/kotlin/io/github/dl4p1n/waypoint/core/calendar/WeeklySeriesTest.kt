package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.plusWeeks
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.assertEquals
import kotlin.test.Test

/** Made-up rota events sent one week at a time. */
class WeeklySeriesTest {
  private val zone = TimeZone.of("America/Chicago")
  private val guesser = SharedFiles.guesser

  private fun shift(uid: String, date: LocalDate, title: String = "Front desk", rrule: String? = null): CalendarOccurrence {
    val start: Instant = LocalDateTime(date, LocalTime(16, 0)).toInstant(zone)
    return CalendarOccurrence(
      uid = uid, occurrence = "", title = title, group = null, summary = title, allDay = false,
      start = start, end = start + 3600.seconds, date = date, endDate = null, location = null,
      description = null, repeats = false, rrule = rrule,
    )
  }

  private val tuesday = LocalDate(2026, 12, 1)

  @Test
  fun three_weeks_in_a_row_is_weekly() {
    val events = (0L..2L).map { shift("s$it", tuesday.plusWeeks(it)) } + shift("other", tuesday, "Inventory")
    assertEquals(setOf("s0", "s1", "s2"), WeeklySeries.seenWeekly(events, zone, guesser::titleStem))
  }

  @Test
  fun two_weeks_or_a_gap_is_not() {
    val two = (0L..1L).map { shift("s$it", tuesday.plusWeeks(it)) }
    assertEquals(emptySet<String>(), WeeklySeries.seenWeekly(two, zone, guesser::titleStem))
    val gap = listOf(0L, 1L, 3L).map { shift("s$it", tuesday.plusWeeks(it)) }
    assertEquals(emptySet<String>(), WeeklySeries.seenWeekly(gap, zone, guesser::titleStem))
  }

  @Test
  fun numbered_titles_share_a_stem_and_rules_are_left_to_their_rrule() {
    val numbered = (0L..2L).map { shift("w$it", tuesday.plusWeeks(it), "Week ${it + 1} meeting") }
    assertEquals(setOf("w0", "w1", "w2"), WeeklySeries.seenWeekly(numbered, zone, guesser::titleStem))
    val ruled = (0L..2L).map { shift("r", tuesday.plusWeeks(it), rrule = "FREQ=DAILY") }
    assertEquals(emptySet<String>(), WeeklySeries.seenWeekly(ruled, zone, guesser::titleStem))
  }

  @Test
  fun seen_weekly_feeds_the_guessers_weekly_meeting_rule() {
    val event = shift("s0", tuesday)
    val calendar = GuessCalendar("Personal")
    val once = guesser.guess(event.toGuessEvent(zone), calendar)
    val weekly = guesser.guess(event.toGuessEvent(zone, seenWeekly = true), calendar)
    assertEquals(once.points.getValue(EventType.Class) + 1, weekly.points.getValue(EventType.Class))
  }
}
