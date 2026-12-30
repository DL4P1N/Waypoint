package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toKotlinTimeZone
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.ItemGroups
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The calendar follow-up (contract sections 5 and 6): To do rows say the event's own type, a calendar event shown as a
 * typed item gives no Time to leave of its own, and Remind me before replaces a series' reminders. Made-up events; the
 * clock and zone are fixed.
 */
class CalendarFollowUpTest {
  private val zone = ZoneId.of("America/Chicago")
  private val day = LocalDate.of(2026, 12, 14)
  private val threshold = SharedFiles.rules.threshold
  private val calendar = CalendarInfo(1, "c1", "Made up", "example.com")

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant()

  private fun event(
    type: EventType,
    title: String,
    hour: Int? = 10,
    id: Long = 1,
    source: TypeSource = TypeSource.User,
    confidence: Int = 100,
    hidden: Boolean = false,
    done: Boolean = false,
    matched: Long? = null,
    remind: Int? = null,
  ) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = hour == null,
      start = hour?.let { at(day, it).toKotlinInstant() }, end = hour?.let { at(day, it + 1).toKotlinInstant() }, date = day.toKotlinLocalDate(),
      endDate = if (hour == null) day.plusDays(1).toKotlinLocalDate() else null,
      location = "Made up hall", repeats = false, type = type, done = done, confidence = confidence, typeSource = source, hidden = hidden,
      matchedItemId = matched, remindBefore = remind,
    )

  // 1. To do rows say the type.

  @Test
  fun a_calendar_row_on_to_do_says_its_own_type() {
    val appointment = CalendarTodo.toItem(event(EventType.Appointment, "Made up dentist", hour = 14), zone)
    assertEquals("Appointment  ·  2:00 PM to 3:00 PM", ItemGroups.rowDetail(appointment))
    assertEquals("Exam", ItemGroups.rowDetail(CalendarTodo.toItem(event(EventType.Exam, "MADE 101 Midterm", hour = null), zone)))
    assertEquals("Work shift", CalendarTodo.toItem(event(EventType.Shift, "Made up shift"), zone).typeName)
    assertEquals("Event  ·  10:00 AM to 11:00 AM", ItemGroups.rowDetail(CalendarTodo.toItem(event(EventType.Event, "Made up party"), zone)))
  }

  // 2. One commitment, one Time to leave.

  @Test
  fun a_calendar_class_shown_as_a_typed_item_stays_a_commitment_but_gives_no_time_to_leave() {
    val leave = calendar.copy(travelMinutes = 20, leaveAlerts = true)
    val own = event(EventType.Class, "MADE 101 Lecture").toCommitment(leave)!!
    val matched = event(EventType.Class, "MADE 101 Lecture", matched = 7).toCommitment(leave)
    assertTrue(own.leaveAlerts)
    // Still there for bedtime and the top bar.
    assertNotNull(matched)
    assertFalse(matched!!.leaveAlerts)
    val now = at(day, 9, 45)
    assertEquals(1, LeaveAlerts.due(listOf(own), now, emptySet()).size)
    assertEquals(0, LeaveAlerts.due(listOf(matched), now, emptySet()).size)
    val commitments = Commitments(emptyList(), listOf(matched), zone.toKotlinTimeZone(), SharedFiles.rules)
    assertEquals("MADE 101 Lecture", commitments.firstOn(day.toKotlinLocalDate())?.title)
    assertEquals("MADE 101 Lecture", commitments.next(at(day, 8).toKotlinInstant())?.title)
  }

  // 4. Remind me before.

  @Test
  fun remind_me_before_wording_matches_the_pc() {
    assertEquals("Remind me before", CalendarCorrections.REMIND_BEFORE)
    assertEquals("No reminder", CalendarCorrections.NO_REMINDER)
    assertEquals(listOf("15 minutes", "1 hour", "The evening before"), CalendarCorrections.REMIND_CHOICES.map(CalendarCorrections::remindChoice))
    assertEquals("Waypoint reminds you 15 minutes before every 'Book club'.", CalendarCorrections.reminding("Book club", 15))
    assertEquals("Waypoint reminds you 1 hour before every 'Book club'.", CalendarCorrections.reminding("Book club", 60))
    assertEquals("Waypoint reminds you the evening before every 'Book club'.", CalendarCorrections.reminding("Book club", -1))
    assertEquals("No reminders for every 'Book club' now.", CalendarCorrections.notReminding("Book club"))
  }

  @Test
  fun remind_me_before_replaces_the_types_own_reminders_with_one() {
    // An exam would get two; with 15 minutes it gets just the one.
    val exam = CalendarReminders.plan(event(EventType.Exam, "MADE 101 Midterm", remind = 15), calendar, zone, threshold)
    assertEquals(listOf(at(day, 9, 45)), exam.map { it.at })
    assertEquals("Starts at 10:00 AM", exam.single().text)
    // A class gets none of its own, but one when asked.
    assertEquals(emptyList<Instant>(), CalendarReminders.plan(event(EventType.Class, "MADE 101 Lecture"), calendar, zone, threshold).map { it.at })
    assertEquals(listOf(at(day, 9)), CalendarReminders.plan(event(EventType.Class, "MADE 101 Lecture", remind = 60), calendar, zone, threshold).map { it.at })
    // The evening before, at 7:00 PM.
    val evening = CalendarReminders.plan(event(EventType.Appointment, "Made up dentist", hour = 14, remind = -1), calendar, zone, threshold)
    assertEquals(listOf(at(day.minusDays(1), 19)), evening.map { it.at })
    assertEquals("Tomorrow at 2:00 PM", evening.single().text)
    // An all-day event is always the evening before.
    val allDay = CalendarReminders.plan(event(EventType.Event, "Made up fair", hour = null, remind = 15), calendar, zone, threshold)
    assertEquals(listOf(at(day.minusDays(1), 19)), allDay.map { it.at })
    assertEquals("Tomorrow", allDay.single().text)
  }

  @Test
  fun remind_me_before_still_never_for_hidden_done_or_reminders_off_but_does_for_an_unsure_guess() {
    assertTrue(CalendarReminders.plan(event(EventType.Event, "Made up", remind = 15, hidden = true), calendar, zone, threshold).isEmpty())
    assertTrue(CalendarReminders.plan(event(EventType.Event, "Made up", remind = 15, done = true), calendar, zone, threshold).isEmpty())
    assertTrue(CalendarReminders.plan(event(EventType.Event, "Made up", remind = 15), calendar.copy(reminders = false), zone, threshold).isEmpty())
    val unsure = event(EventType.Appointment, "Made up", source = TypeSource.Guess, confidence = threshold - 1)
    assertTrue(CalendarReminders.plan(unsure, calendar, zone, threshold).isEmpty())
    assertEquals(1, CalendarReminders.plan(unsure.copy(remindBefore = 15), calendar, zone, threshold).size)
  }

  @Test
  fun the_series_rule_wins_over_the_title_rule() {
    val stem: (String) -> String = { it.lowercase() }
    val rules = listOf(
      TypeRule(TypeRuleScope.Title, "book club", null, remindBefore = 60),
      TypeRule(TypeRuleScope.Series, "s1", EventType.Event, remindBefore = 15),
      TypeRule(TypeRuleScope.Series, "s3", EventType.Event),
    )
    assertEquals(15, CalendarReminders.remindBefore("s1", "Book club", rules, stem))
    // A part split off a series goes by its rule, until it has one of its own.
    val series = listOf(TypeRule(TypeRuleScope.Series, "s4@google.com", null, remindBefore = 30))
    val split = "s4_R20270105T150000@google.com"
    assertEquals(30, CalendarReminders.remindBefore(split, "Chess", series, stem))
    assertNull(CalendarReminders.remindBefore(split, "Chess", series + TypeRule(TypeRuleScope.Series, split, EventType.Class), stem))
    assertEquals(60, CalendarReminders.remindBefore("s2", "Book club", rules, stem))
    assertEquals(60, CalendarReminders.remindBefore("s3", "Book club", rules, stem))
    assertNull(CalendarReminders.remindBefore("s4", "Chess", rules, stem))
  }
}
