package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.calendar.TypeRule
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/**
 * Reminders for calendar events by type and Remind me before (plan 2.7), as the Android app's CalendarRemindersTest,
 * on the shared port. Made-up events; the clock and zone are fixed.
 */
class CalendarRemindersTest {
  private val zone = TimeZone.of("America/Chicago")
  private val day = LocalDate(2026, 12, 14)
  private val before = day.minus(1, DateTimeUnit.DAY)
  private val threshold = SharedFiles.rules.threshold
  private val calendar = CalendarInfo(1, "c1", "Made up", "example.com")

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = LocalDateTime(date.year, date.month, date.day, hour, minute).toInstant(zone)

  private fun event(type: EventType, title: String, hour: Int? = 10, id: Long = 1, remind: Int? = null) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = hour == null,
      start = hour?.let { at(day, it) }, end = hour?.let { at(day, it + 1) }, date = day,
      endDate = if (hour == null) day.plus(1, DateTimeUnit.DAY) else null,
      location = null, repeats = false, type = type, confidence = 90, remindBefore = remind,
    )

  private fun times(o: StoredOccurrence, info: CalendarInfo? = calendar, leave: Boolean = true) = CalendarReminders.plan(o, info, zone, threshold, leave).map { it.at }

  @Test
  fun anExamGetsADayBeforeAnd45MinutesBeforeWithGotIt() {
    val plan = CalendarReminders.plan(event(EventType.Exam, "MADE 101 Midterm"), calendar, zone, threshold)
    assertEquals(listOf(at(before, 10), at(day, 9, 15)), plan.map { it.at })
    assertEquals(listOf("Tomorrow at 10:00 AM", "Starts at 10:00 AM"), plan.map { it.text })
    assertTrue(plan.all { it.gotIt && it.title == "MADE 101 Midterm" })
    assertEquals(listOf("calendar:1@${at(day, 10)}/0", "calendar:1@${at(day, 10)}/1"), plan.map { it.key })
  }

  @Test
  fun anAppointmentGetsTheEveningBeforeThen30MinutesOrTimeToLeave() {
    val dentist = event(EventType.Appointment, "Made up dentist", hour = 14)
    val plan = CalendarReminders.plan(dentist, calendar, zone, threshold)
    assertEquals(listOf(at(before, 19), at(day, 13, 30)), plan.map { it.at })
    assertEquals("Tomorrow: Made up dentist at 2:00 PM", plan[0].text)
    assertTrue(plan.all { it.gotIt })
    val leaving = calendar.copy(travelMinutes = 20, leaveAlerts = true)
    assertEquals(listOf(at(before, 19)), times(dentist, leaving))
    // A phone without Time to leave keeps the 30 minutes before.
    assertEquals(listOf(at(before, 19), at(day, 13, 30)), times(dentist, leaving, leave = false))
    // Typed in the regular schedule too, with Time to leave: that says when to go, so only the evening before is left.
    assertEquals(listOf(at(before, 19)), CalendarReminders.plan(dentist, calendar, zone, threshold, leaveFromSchedule = true).map { it.at })
    assertEquals(listOf(at(before, 19)), CalendarReminders.planAll(listOf(dentist), mapOf(1L to calendar), zone, threshold, scheduleLeaves = setOf(1L)).map { it.at })
    assertEquals(2, CalendarReminders.planAll(listOf(dentist), mapOf(1L to calendar), zone, threshold, scheduleLeaves = setOf(2L)).size)
    assertEquals(2, CalendarReminders.plan(dentist, calendar, zone, threshold, leaveAlerts = false, leaveFromSchedule = true).size)
    // The user's own Remind me before is never dropped.
    assertEquals(listOf(at(day, 13, 0)), CalendarReminders.plan(dentist.copy(remindBefore = 60), calendar, zone, threshold, leaveFromSchedule = true).map { it.at })
    // An exam in a class's slot keeps both of its own.
    assertEquals(2, CalendarReminders.plan(event(EventType.Exam, "MADE 101 Midterm"), calendar, zone, threshold, leaveFromSchedule = true).size)
  }

  @Test
  fun aDeadlineGetsTheEveningBeforeAndTheRestGetNone() {
    val paper = CalendarReminders.plan(event(EventType.Deadline, "Paper 2", hour = 22), calendar, zone, threshold)
    assertEquals(listOf(at(before, 19)), paper.map { it.at })
    assertEquals("Due tomorrow at 10:00 PM", paper[0].text)
    assertEquals("Due tomorrow", CalendarReminders.plan(event(EventType.Deadline, "Form", hour = null), calendar, zone, threshold).single().text)
    for (type in listOf(EventType.Class, EventType.Shift, EventType.Event)) assertEquals(emptyList(), times(event(type, "Made up")))
    assertEquals(emptyList(), times(event(EventType.Exam, "Exam week", hour = null)))
  }

  @Test
  fun noneWhenOffHiddenDoneShownAsAnItemOrUnsureWithoutUsually() {
    val exam = event(EventType.Exam, "Final")
    assertEquals(emptyList(), times(exam, calendar.copy(reminders = false)))
    assertEquals(emptyList(), times(exam.copy(hidden = true)))
    assertEquals(emptyList(), times(exam.copy(done = true)))
    assertEquals(emptyList(), times(exam.copy(matchedItemId = 7)))
    assertEquals(emptyList(), times(exam, null))
    val unsure = exam.copy(typeSource = TypeSource.Guess, confidence = threshold - 1)
    assertEquals(emptyList(), times(unsure))
    assertEquals(2, times(unsure, calendar.copy(usually = EventType.Exam)).size)
    assertEquals(2, times(exam.copy(typeSource = TypeSource.User, confidence = 0)).size)
    // Remind me before is asked for, so an unsure guess still gets it.
    assertEquals(1, times(unsure.copy(remindBefore = 15)).size)
  }

  @Test
  fun remindMeBeforeReplacesTheTypesOwn() {
    val club = CalendarReminders.plan(event(EventType.Event, "Book club", hour = 18, remind = 15), calendar, zone, threshold).single()
    assertEquals(at(day, 17, 45), club.at)
    assertEquals("Starts at 6:00 PM", club.text)
    assertTrue(club.gotIt)
    assertTrue(club.key.endsWith("/9"))

    val evening = CalendarReminders.plan(event(EventType.Exam, "Final", remind = CalendarCorrections.EVENING_BEFORE), calendar, zone, threshold).single()
    assertEquals(at(before, 19), evening.at)
    assertEquals("Tomorrow at 10:00 AM", evening.text)

    assertEquals("Due at 10:00 PM", CalendarReminders.plan(event(EventType.Deadline, "Paper", hour = 22, remind = 60), calendar, zone, threshold).single().text)
    // An all-day event is always reminded the evening before.
    val allDay = CalendarReminders.plan(event(EventType.Event, "Fair", hour = null, remind = 60), calendar, zone, threshold).single()
    assertEquals(at(before, 19) to "Tomorrow", allDay.at to allDay.text)
    // A reminder at or after the start isn't one.
    assertEquals(emptyList(), times(event(EventType.Event, "Late", hour = 0, remind = 0)))
  }

  @Test
  fun theSeriesRuleWinsOverTheTitleRule() {
    val rules = listOf(TypeRule(TypeRuleScope.Title, "book club", null, false, 60), TypeRule(TypeRuleScope.Series, "u1", null, false, 15))
    val stem: (String) -> String = { it.lowercase() }
    assertEquals(15, CalendarReminders.remindBefore("u1", "Book club", rules, stem))
    assertEquals(60, CalendarReminders.remindBefore("u2", "Book Club", rules, stem))
    assertNull(CalendarReminders.remindBefore("u3", "Chess", rules, stem))
    // A part split off a series goes by its rule, until it has one of its own, even one with no reminder.
    val series = listOf(TypeRule(TypeRuleScope.Series, "u4@google.com", null, remindBefore = 30))
    val split = "u4_R20270105T150000@google.com"
    assertEquals(30, CalendarReminders.remindBefore(split, "Chess", series, stem))
    assertNull(CalendarReminders.remindBefore(split, "Chess", series + TypeRule(TypeRuleScope.Series, split, EventType.Class), stem))
  }

  @Test
  fun theLatestDueOneShowsOnceAndNoneAfterItStarts() {
    val plan = CalendarReminders.plan(event(EventType.Exam, "Final"), calendar, zone, threshold)
    assertEquals(listOf(plan[1].key), CalendarReminders.due(plan, at(day, 9, 20), emptySet()).map { it.key })
    assertEquals(emptyList(), CalendarReminders.due(plan, at(day, 9, 20), setOf(plan[1].key)))
    assertEquals(emptyList(), CalendarReminders.due(plan, at(day, 10, 1), emptySet()))
    assertEquals(plan[1].at, CalendarReminders.nextAt(plan, at(before, 10, 0), setOf(plan[0].key)))
    assertEquals(plan[0].group, plan[1].group)
  }
}
