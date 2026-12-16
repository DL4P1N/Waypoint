package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.Commitments
import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toJavaDayOfWeek
import kotlinx.datetime.toKotlinDayOfWeek
import kotlinx.datetime.toKotlinLocalTime
import kotlinx.datetime.toKotlinTimeZone
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The regular schedule's form, the shift rule, Time to leave and the top bar's words. Made-up data; Dec 7 2026 is a Monday. */
class ScheduleLogicTest {
  private val zone = ZoneId.of("America/Chicago")
  private val monday = LocalDate.of(2026, 12, 7)

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant()

  private val good =
    ScheduleDraft(name = " CS 101 ", days = setOf(WEDNESDAY, MONDAY), start = LocalTime.of(9, 0), end = LocalTime.of(10, 15), place = "ABC 100 ", travel = "20")

  // The form.

  @Test
  fun a_good_draft_saves_trimmed_with_its_days_in_order() {
    assertNull(ScheduleForm.problem(good, others = 0))
    val entry = ScheduleForm.toEntry(good, "7")
    assertEquals("CS 101", entry.name)
    assertEquals("ABC 100", entry.place)
    assertEquals(listOf(MONDAY, WEDNESDAY), entry.days.map { it.toJavaDayOfWeek() })
    assertEquals(20, entry.travelMinutes)
    assertEquals("CS 101  Mon, Wed  9:00 AM to 10:15 AM  ABC 100", ScheduleForm.label(entry))
  }

  @Test
  fun the_form_says_what_is_missing_in_plain_words() {
    assertEquals("Give it a name, like CS 101 or Soccer practice.", ScheduleForm.problem(good.copy(name = "  "), 0))
    assertEquals("Keep the name under 80 characters.", ScheduleForm.problem(good.copy(name = "x".repeat(81)), 0))
    assertEquals("Pick the days CS 101 happens.", ScheduleForm.problem(good.copy(days = emptySet()), 0))
    assertEquals("Pick when CS 101 starts and ends.", ScheduleForm.problem(good.copy(end = null), 0))
    assertEquals("CS 101 has to end after it starts.", ScheduleForm.problem(good.copy(end = LocalTime.of(9, 0)), 0))
    assertEquals("Minutes to get there has to be between 0 and 240.", ScheduleForm.problem(good.copy(travel = "241"), 0))
    assertEquals("The last day has to come after the first day.", ScheduleForm.problem(good.copy(startsOn = monday, endsOn = monday.minusDays(1)), 0))
    assertEquals("Keep it to 30 or fewer.", ScheduleForm.problem(good, others = 30))
    assertNull(ScheduleForm.problem(good.copy(travel = ""), 29))
  }

  @Test
  fun a_work_shift_never_gets_time_to_leave() {
    val shift = ScheduleForm.toEntry(good.copy(name = "Front desk", type = EventType.Shift, leaveAlerts = true), "8")
    assertFalse(shift.leaveAlerts)
    assertFalse(ScheduleForm.offersLeave(EventType.Shift))
    assertEquals("Work shift", ScheduleForm.typeName(EventType.Shift))
  }

  @Test
  fun saved_replies_count_what_waypoint_uses() {
    assertEquals("Saved. Your regular schedule is empty now.", ScheduleForm.saved(0))
    assertEquals("Saved. Waypoint uses it straight away.", ScheduleForm.saved(1))
    assertEquals("Saved. Waypoint uses these 3 straight away.", ScheduleForm.saved(3))
  }

  // Types from a calendar.

  private fun occurrence(uid: String, title: String, start: Instant, minutes: Long, rrule: String? = null) =
    CalendarOccurrence(
      uid = uid, occurrence = "", title = title, group = null, summary = title, allDay = false, start = start.toKotlinInstant(),
      end = start.plusSeconds(minutes * 60).toKotlinInstant(), date = start.atZone(zone).toLocalDate().toKotlinLocalDate(), endDate = null, location = null,
      description = null, repeats = rrule != null, rrule = rrule,
    )

  @Test
  fun a_shift_is_never_guessed_unless_the_calendar_says_so() {
    val shift = occurrence("s1", "Closing shift", at(monday, 17), 6 * 60)
    val work = GuessCalendar("Work", "outlook.office365.com")

    val guessed = CalendarTyping.type(listOf(shift), work, zone, SharedFiles.guesser).single()
    assertEquals(EventType.Event, guessed.type)
    assertEquals(EventType.Shift, guessed.guess)

    val told = CalendarTyping.type(listOf(shift), work.copy(usually = EventType.Shift), zone, SharedFiles.guesser).single()
    assertEquals(EventType.Shift, told.type)

    val ruled = CalendarTyping.type(listOf(shift), work, zone, SharedFiles.guesser, listOf(TypeRule(TypeRuleScope.Series, "s1", EventType.Shift))).single()
    assertEquals(EventType.Shift, ruled.type)
    assertEquals(TypeSource.User, ruled.source)
  }

  @Test
  fun other_types_are_guessed_as_the_shared_vectors_say() {
    val lecture = occurrence("c1", "CS 220 Lecture", at(monday, 9), 50, rrule = "FREQ=WEEKLY;BYDAY=MO,WE,FR")
    val dentist = occurrence("d1", "Dentist", at(monday, 10), 60)
    val typed = CalendarTyping.type(listOf(lecture, dentist), GuessCalendar("Personal", "calendar.google.com"), zone, SharedFiles.guesser)
    assertEquals(listOf(EventType.Class, EventType.Appointment), typed.map { it.type })
  }

  // Time to leave.

  private val lecture =
    ScheduleEntry(
      "1",
      "CS 101",
      EventType.Class,
      setOf(MONDAY, WEDNESDAY, FRIDAY).map { it.toKotlinDayOfWeek() }.toSet(),
      LocalTime.of(9, 0).toKotlinLocalTime(),
      LocalTime.of(10, 15).toKotlinLocalTime(),
      place = "ABC 100",
      travelMinutes = 20,
    )

  private fun commitments(vararg entries: ScheduleEntry) = Commitments(entries.toList(), emptyList(), zone.toKotlinTimeZone(), SharedFiles.rules)

  @Test
  fun the_heads_up_comes_15_minutes_before_leaving_then_time_to_leave() {
    val c = commitments(lecture)
    val upcoming = LeaveAlerts.upcoming(c, monday)
    // Leave by 8:40, heads-up at 8:25.
    assertEquals(at(monday, 8, 25), LeaveAlerts.nextAt(upcoming, at(monday, 7), emptySet()))
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 8, 24), emptySet(), zone = zone).isEmpty())

    val warning = LeaveAlerts.due(upcoming, at(monday, 8, 25), emptySet(), zone = zone).single()
    assertEquals(LeaveStage.Warning, warning.stage)
    assertEquals("CS 101 coming up", warning.title)
    assertEquals("Leave by 8:40 AM. ABC 100", warning.text)

    val sent = setOf(warning.key)
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 8, 30), sent, zone = zone).isEmpty())
    assertEquals(at(monday, 8, 40), LeaveAlerts.nextAt(upcoming, at(monday, 8, 30), sent))
    val leave = LeaveAlerts.due(upcoming, at(monday, 8, 40), sent, zone = zone).single()
    assertEquals("Time to leave", leave.title)
    assertEquals("CS 101, ABC 100", leave.text)
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 9, 0), sent + leave.key, zone = zone).isEmpty())
  }

  @Test
  fun a_missed_heads_up_is_skipped_once_it_is_time_to_leave() {
    val upcoming = LeaveAlerts.upcoming(commitments(lecture), monday)
    val due = LeaveAlerts.due(upcoming, at(monday, 8, 45), emptySet(), zone = zone)
    assertEquals(listOf(LeaveStage.LeaveNow), due.map { it.stage })
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 9, 5), emptySet(), zone = zone).isEmpty())
  }

  @Test
  fun no_alert_for_a_shift_or_without_a_way_to_get_there() {
    val shift = lecture.copy(id = "2", name = "Front desk", type = EventType.Shift, leaveAlerts = true)
    val home = lecture.copy(id = "3", name = "Study group", travelMinutes = 0)
    val off = lecture.copy(id = "4", name = "Lab", leaveAlerts = false)
    val upcoming = LeaveAlerts.upcoming(commitments(shift, home, off), monday)
    assertNull(LeaveAlerts.nextAt(upcoming, at(monday, 6), emptySet()))
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 8, 50), emptySet(), zone = zone).isEmpty())
  }

  @Test
  fun a_heads_up_waits_while_something_else_is_going_on() {
    val upcoming = LeaveAlerts.upcoming(commitments(lecture), monday)
    assertTrue(LeaveAlerts.due(upcoming, at(monday, 8, 30), emptySet(), busy = true, zone = zone).isEmpty())
    assertEquals(1, LeaveAlerts.due(upcoming, at(monday, 8, 40), emptySet(), busy = true, zone = zone).size)
  }

  // The top bar.

  @Test
  fun the_top_bar_names_the_next_commitment_and_when_to_leave() {
    val next = commitments(lecture).next(at(monday, 7).toKotlinInstant())!!
    assertEquals("Next: CS 101, today 9:00 AM", NextCommitmentWords.title(next, LocalDateTime.of(monday, LocalTime.of(7, 0)), zone))
    assertEquals("ABC 100  ·  Leave by 8:40 AM", NextCommitmentWords.detail(next, zone))

    val later = commitments(lecture).next(at(monday, 11).toKotlinInstant())!!
    assertEquals("Next: CS 101, Wednesday 9:00 AM", NextCommitmentWords.title(later, LocalDateTime.of(monday, LocalTime.of(11, 0)), zone))
    assertEquals("tomorrow", NextCommitmentWords.day(monday.plusDays(1), monday))
    assertEquals("Mon, Dec 14", NextCommitmentWords.day(monday.plusDays(7), monday))
  }

  @Test
  fun to_dos_next_figure_has_the_time_then_the_title_day_and_leave_by() {
    val next = commitments(lecture).next(at(monday, 7).toKotlinInstant())!!
    assertEquals("9:00 AM", NextCommitmentWords.figureTime(next, zone))
    assertEquals("next: CS 101  ·  leave by 8:40 AM", NextCommitmentWords.figureLabel(next, LocalDateTime.of(monday, LocalTime.of(7, 0)), zone))

    val later = commitments(lecture).next(at(monday, 11).toKotlinInstant())!!
    assertEquals("next: CS 101, Wednesday  ·  leave by 8:40 AM", NextCommitmentWords.figureLabel(later, LocalDateTime.of(monday, LocalTime.of(11, 0)), zone))
  }

  @Test
  fun a_shift_shows_without_leave_by() {
    val shift = lecture.copy(type = EventType.Shift, name = "Front desk", place = null)
    val next = commitments(shift).next(at(monday, 7).toKotlinInstant())!!
    assertNull(NextCommitmentWords.detail(next, zone))
  }
}
