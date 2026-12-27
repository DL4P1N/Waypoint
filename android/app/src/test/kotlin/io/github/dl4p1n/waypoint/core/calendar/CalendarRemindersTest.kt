package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reminders for calendar events by type (plan 2.7, the contract's section 4), with the times of the PC's
 * Exams_and_appointments_get_reminders_by_type test. Made-up events; the clock and zone are fixed.
 */
class CalendarRemindersTest {
  private val zone = ZoneId.of("America/Chicago")
  private val day = LocalDate.of(2026, 12, 14)
  private val threshold = SharedFiles.rules.threshold
  private val calendar = CalendarInfo(1, "c1", "Made up", "example.com")

  private fun at(date: LocalDate, hour: Int, minute: Int = 0) = LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant()

  private fun event(type: EventType, title: String, hour: Int? = 10, id: Long = 1, source: TypeSource = TypeSource.Guess, confidence: Int = 90, hidden: Boolean = false, done: Boolean = false, matched: Long? = null) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = hour == null,
      start = hour?.let { at(day, it).toKotlinInstant() }, end = hour?.let { at(day, it + 1).toKotlinInstant() }, date = day.toKotlinLocalDate(),
      endDate = if (hour == null) day.plusDays(1).toKotlinLocalDate() else null,
      location = null, repeats = false, type = type, done = done, confidence = confidence, typeSource = source, hidden = hidden, matchedItemId = matched,
    )

  private fun times(o: StoredOccurrence, info: CalendarInfo? = calendar) = CalendarReminders.plan(o, info, zone, threshold).map { it.at }

  @Test
  fun an_exam_gets_a_day_before_and_45_minutes_before_with_got_it() {
    val plan = CalendarReminders.plan(event(EventType.Exam, "MADE 101 Midterm"), calendar, zone, threshold)
    assertEquals(listOf(at(day.minusDays(1), 10), at(day, 9, 15)), plan.map { it.at })
    assertEquals(listOf("Tomorrow at 10:00 AM", "Starts at 10:00 AM"), plan.map { it.text })
    assertTrue(plan.all { it.gotIt && it.title == "MADE 101 Midterm" })
  }

  @Test
  fun an_appointment_gets_the_evening_before_then_30_minutes_or_time_to_leave() {
    val dentist = event(EventType.Appointment, "Made up dentist", hour = 14)
    val plan = CalendarReminders.plan(dentist, calendar, zone, threshold)
    assertEquals(listOf(at(day.minusDays(1), 19), at(day, 13, 30)), plan.map { it.at })
    assertEquals("Tomorrow: Made up dentist at 2:00 PM", plan[0].text)
    assertTrue(plan.all { it.gotIt })
    // With Time to leave on and minutes to get there, the leave alerts take the second one.
    assertEquals(listOf(at(day.minusDays(1), 19)), times(dentist, calendar.copy(travelMinutes = 20, leaveAlerts = true)))
    assertEquals(2, times(dentist, calendar.copy(travelMinutes = 0, leaveAlerts = true)).size)
    // Typed in the regular schedule too, with Time to leave: that says when to go, so only the evening before is left.
    assertEquals(listOf(at(day.minusDays(1), 19)), CalendarReminders.plan(dentist, calendar, zone, threshold, leaveFromSchedule = true).map { it.at })
    assertEquals(listOf(at(day.minusDays(1), 19)), CalendarReminders.planAll(listOf(dentist), mapOf(1L to calendar), zone, threshold, scheduleLeaves = setOf(dentist.id)).map { it.at })
    assertEquals(2, CalendarReminders.planAll(listOf(dentist), mapOf(1L to calendar), zone, threshold, scheduleLeaves = setOf(dentist.id + 1)).size)
    // The user's own Remind me before is never dropped.
    assertEquals(listOf(at(day, 13, 0)), CalendarReminders.plan(dentist.copy(remindBefore = 60), calendar, zone, threshold, leaveFromSchedule = true).map { it.at })
  }

  @Test
  fun a_deadline_gets_the_evening_before_and_the_rest_get_none() {
    val paper = CalendarReminders.plan(event(EventType.Deadline, "Paper 2", hour = 22), calendar, zone, threshold)
    assertEquals(listOf(at(day.minusDays(1), 19)), paper.map { it.at })
    assertEquals("Due tomorrow at 10:00 PM", paper[0].text)
    assertEquals("Due tomorrow", CalendarReminders.plan(event(EventType.Deadline, "Form", hour = null), calendar, zone, threshold).single().text)
    for (type in listOf(EventType.Class, EventType.Shift, EventType.Event)) assertEquals(emptyList<Any>(), times(event(type, "Made up")))
    // An all-day exam or appointment has no time to go by.
    assertEquals(emptyList<Any>(), times(event(EventType.Exam, "Exam week", hour = null)))
  }

  @Test
  fun none_when_off_hidden_done_shown_as_an_item_or_unsure_without_usually() {
    val exam = event(EventType.Exam, "Final")
    assertEquals(emptyList<Any>(), times(exam, calendar.copy(reminders = false)))
    assertEquals(emptyList<Any>(), times(exam.copy(hidden = true)))
    assertEquals(emptyList<Any>(), times(exam.copy(done = true)))
    assertEquals(emptyList<Any>(), times(exam.copy(matchedItemId = 7)))
    assertEquals(emptyList<Any>(), times(exam, null))
    val unsure = exam.copy(typeSource = TypeSource.Guess, confidence = threshold - 1)
    assertEquals(emptyList<Any>(), times(unsure))
    assertEquals(2, times(unsure, calendar.copy(usually = EventType.Exam)).size)
    // A correction is sure, whatever the guesser said.
    assertEquals(2, times(exam.copy(typeSource = TypeSource.User, confidence = 0)).size)
  }

  @Test
  fun the_latest_due_one_shows_once_and_none_after_it_starts() {
    val plan = CalendarReminders.plan(event(EventType.Exam, "Final"), calendar, zone, threshold)
    // Both missed: only the 45 minutes one shows.
    val due = CalendarReminders.due(plan, at(day, 9, 20), emptySet())
    assertEquals(listOf(plan[1].key), due.map { it.key })
    assertEquals(emptyList<Any>(), CalendarReminders.due(plan, at(day, 9, 20), setOf(plan[1].key)))
    assertEquals(emptyList<Any>(), CalendarReminders.due(plan, at(day, 10, 1), emptySet()))
    assertEquals(listOf(plan[0].key), CalendarReminders.due(plan, at(day.minusDays(1), 10, 0), emptySet()).map { it.key })
    assertEquals(plan[1].at, CalendarReminders.nextAt(plan, at(day.minusDays(1), 10, 0), setOf(plan[0].key)))
    assertEquals(plan[0].group, plan[1].group)
  }

  private fun chosen(minutes: Int) = CalendarReminders.plan(event(EventType.Event, "Book club").copy(remindBefore = minutes), calendar, zone, threshold)

  @Test
  fun a_new_remind_me_before_rings_once_after_another_choice_rang_and_the_same_choice_never_twice() {
    val hour = chosen(60)
    val quarter = chosen(15)
    val shown = CalendarReminders.due(hour, at(day, 9), emptySet())
    assertEquals(1, shown.size)
    var sent = CalendarReminders.withShown(emptySet(), shown, at(day, 9))
    assertEquals(emptyList<Any>(), CalendarReminders.due(hour, at(day, 9, 5), sent))

    // At 9:10 it's made 15 minutes: that rings at 9:45, once.
    assertEquals(at(day, 9, 45), CalendarReminders.nextAt(quarter, at(day, 9, 10), sent))
    assertEquals(emptyList<Any>(), CalendarReminders.due(quarter, at(day, 9, 10), sent))
    val again = CalendarReminders.due(quarter, at(day, 9, 45), sent)
    assertEquals(1, again.size)
    sent = CalendarReminders.withShown(sent, again, at(day, 9, 45))
    assertEquals(emptyList<Any>(), CalendarReminders.due(quarter, at(day, 9, 46), sent))

    // Back to an hour, or to the evening before, whose times have been: nothing.
    assertEquals(emptyList<Any>(), CalendarReminders.due(hour, at(day, 9, 50), sent))
    assertEquals(emptyList<Any>(), CalendarReminders.due(chosen(-1), at(day, 9, 50), sent))
  }

  @Test
  fun what_an_earlier_version_sent_never_rings_again_after_the_update_and_a_new_choice_does() {
    val hour = chosen(60)
    val exam = CalendarReminders.plan(event(EventType.Exam, "Final", id = 2), calendar, zone, threshold)
    // The key it kept said only that a Remind me before rang.
    val old = setOf("${hour.single().group}/9", exam[1].key)
    val sent = CalendarReminders.upgraded(old, at(day, 9, 20))
    assertEquals(sent, CalendarReminders.upgraded(sent, at(day, 9, 30)))
    assertEquals(emptyList<Any>(), CalendarReminders.due(hour + exam, at(day, 9, 20), sent))
    assertEquals(at(day, 9, 45), CalendarReminders.nextAt(chosen(15), at(day, 9, 20), sent))
    assertEquals(1, CalendarReminders.due(chosen(15), at(day, 9, 45), sent).size)
    // The app keeps two days of them by the start in each.
    val start = at(day, 10).toString()
    for (key in sent + CalendarReminders.withShown(emptySet(), hour, at(day, 9))) assertEquals(start, key.substringAfter('@').substringBefore('/'))
  }
}
