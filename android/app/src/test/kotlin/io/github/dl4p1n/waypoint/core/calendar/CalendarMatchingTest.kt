package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A typed item and a calendar event are the same thing (plan 2.5), the PC's CalendarMatching rules, with the cases of
 * its CalendarLinkSyncTests. Made-up titles.
 */
class CalendarMatchingTest {
  private val matching = CalendarMatching(SharedFiles.guesser)
  private val day = LocalDate.of(2026, 12, 11)

  @Test
  fun a_typed_deadline_matches_the_same_calendar_deadline_and_not_another() {
    // The PC's A_typed_item_and_the_same_calendar_event_show_as_one_row.
    assertTrue(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Paper 2 [MADE 101]", day, null))
    assertFalse(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Lab report [MADE 101]", day, null))
  }

  @Test
  fun the_dates_must_be_the_same() {
    assertFalse(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Paper 2", day.plusDays(1), null))
  }

  @Test
  fun the_kinds_must_fit() {
    for (type in EventType.entries) {
      assertEquals(type == EventType.Deadline, CalendarMatching.kindsFit(ItemKind.Deadline, type))
      assertEquals(type == EventType.Deadline, CalendarMatching.kindsFit(ItemKind.Task, type))
      assertEquals(type == EventType.Exam, CalendarMatching.kindsFit(ItemKind.Exam, type))
      val meeting = type in setOf(EventType.Class, EventType.Appointment, EventType.Event, EventType.Shift)
      assertEquals(meeting, CalendarMatching.kindsFit(ItemKind.Event, type))
      assertEquals(meeting, CalendarMatching.kindsFit(ItemKind.Reminder, type))
      assertFalse(CalendarMatching.kindsFit(ItemKind.Shopping, type))
    }
  }

  @Test
  fun times_more_than_an_hour_apart_dont_match_and_no_time_has_nothing_to_disagree_with() {
    val ten = LocalTime.of(10, 0)
    assertTrue(matching.isSame(ItemKind.Event, "Dentist", day, ten, EventType.Appointment, "Dentist", day, LocalTime.of(11, 0)))
    assertFalse(matching.isSame(ItemKind.Event, "Dentist", day, ten, EventType.Appointment, "Dentist", day, LocalTime.of(11, 0, 30)))
    assertTrue(matching.isSame(ItemKind.Event, "Dentist", day, null, EventType.Appointment, "Dentist", day, LocalTime.of(18, 0)))
  }

  @Test
  fun titles_match_when_one_holds_the_other_or_most_words_are_shared() {
    assertTrue(matching.titlesMatch("Lab report", "Lab report due [CHEM 110]"))
    assertTrue(matching.titlesMatch("the essay draft", "Essay draft"))
    // 3 of 5 words shared is 0.6 of the longer one.
    assertTrue(matching.titlesMatch("history essay final draft notes", "history essay draft"))
    assertTrue(matching.titlesMatch("history essay final draft notes", "history essay draft outline"))
    assertFalse(matching.titlesMatch("history essay final draft notes", "history paper outline"))
    // Words must line up whole: "lab" isn't in "label".
    assertFalse(matching.titlesMatch("Lab", "Label printer"))
    assertFalse(matching.titlesMatch("the", "Paper"))
  }

  @Test
  fun each_event_takes_the_first_item_not_taken_yet() {
    val items = listOf(MatchItem(1, ItemKind.Deadline, "Paper 2", day, null), MatchItem(2, ItemKind.Exam, "Midterm", day, LocalTime.of(10, 0)))
    val events =
      listOf(
        MatchEvent(10, EventType.Deadline, "Paper 2", day, LocalTime.of(23, 59)),
        MatchEvent(11, EventType.Deadline, "Paper 2", day, LocalTime.of(23, 59)),
        MatchEvent(12, EventType.Exam, "MADE 101 Midterm", day, LocalTime.of(10, 30)),
      )
    assertEquals(mapOf(10L to 1L, 12L to 2L), matching.match(items, events))
  }
}
