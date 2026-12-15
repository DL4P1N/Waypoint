package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus

/**
 * The Android app's CalendarMatchingTest (the PC's CalendarMatching rules, with the cases of its
 * CalendarLinkSyncTests), on both phones. Made-up titles.
 */
class CalendarMatchingTest {
  private val matching = CalendarMatching(SharedFiles.guesser)
  private val day = LocalDate(2026, 12, 11)

  @Test
  fun aTypedDeadlineMatchesTheSameCalendarDeadlineAndNotAnother() {
    assertTrue(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Paper 2 [MADE 101]", day, null))
    assertFalse(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Lab report [MADE 101]", day, null))
  }

  @Test
  fun theDatesMustBeTheSame() {
    assertFalse(matching.isSame(ItemKind.Deadline, "Paper 2", day, null, EventType.Deadline, "Paper 2", day.plus(1, DateTimeUnit.DAY), null))
  }

  @Test
  fun theKindsMustFit() {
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
  fun timesMoreThanAnHourApartDontMatchAndNoTimeHasNothingToDisagreeWith() {
    val ten = LocalTime(10, 0)
    assertTrue(matching.isSame(ItemKind.Event, "Dentist", day, ten, EventType.Appointment, "Dentist", day, LocalTime(11, 0)))
    assertFalse(matching.isSame(ItemKind.Event, "Dentist", day, ten, EventType.Appointment, "Dentist", day, LocalTime(11, 0, 30)))
    assertTrue(matching.isSame(ItemKind.Event, "Dentist", day, null, EventType.Appointment, "Dentist", day, LocalTime(18, 0)))
  }

  @Test
  fun titlesMatchWhenOneHoldsTheOtherOrMostWordsAreShared() {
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
  fun eachEventTakesTheFirstItemNotTakenYet() {
    val items = listOf(MatchItem(1, ItemKind.Deadline, "Paper 2", day, null), MatchItem(2, ItemKind.Exam, "Midterm", day, LocalTime(10, 0)))
    val events =
      listOf(
        MatchEvent(10, EventType.Deadline, "Paper 2", day, LocalTime(23, 59)),
        MatchEvent(11, EventType.Deadline, "Paper 2", day, LocalTime(23, 59)),
        MatchEvent(12, EventType.Exam, "MADE 101 Midterm", day, LocalTime(10, 30)),
      )
    assertEquals(mapOf(10L to 1L, 12L to 2L), matching.match(items, events))
  }
}
