package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.TUESDAY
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

/** Made-up schedules. Dec 7 2026 is a Monday. */
class CommitmentsTest {
  private val zone = ZoneId.of("America/Chicago")
  private val monday = LocalDate.of(2026, 12, 7)

  private val lecture = ScheduleEntry(
    id = "entry-1", name = "CS 220", type = EventType.Class, days = setOf(MONDAY, WEDNESDAY),
    start = LocalTime.of(9, 0), end = LocalTime.of(9, 50), place = "ABC 100", travelMinutes = 20,
  )

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant =
    LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant()

  private fun occurrence(uid: String, title: String, start: Instant, minutes: Long, group: String? = null, allDay: Boolean = false) =
    CalendarOccurrence(
      uid = uid, occurrence = "", title = title, group = group, summary = title, allDay = allDay,
      start = if (allDay) null else start.toKotlinInstant(), end = if (allDay) null else start.plusSeconds(minutes * 60).toKotlinInstant(),
      date = start.atZone(zone).toLocalDate().toKotlinLocalDate(), endDate = null, location = null, description = null,
      repeats = false, rrule = null,
    )

  private fun commitments(entries: List<ScheduleEntry>, calendar: List<Commitment> = emptyList()) =
    Commitments(entries, calendar, zone, SharedFiles.rules)

  @Test
  fun an_entry_happens_on_its_days_between_its_first_and_last_day() {
    val term = lecture.copy(startsOn = monday, endsOn = monday.plusDays(9), skipDates = setOf(monday.plusDays(7)))
    assertTrue(term.happensOn(monday))
    assertFalse(term.happensOn(monday.plusDays(1)))
    assertFalse(term.happensOn(monday.minusDays(7)))
    assertFalse(term.happensOn(monday.plusDays(7)))
    assertTrue(term.happensOn(monday.plusDays(9)))
    assertFalse(term.happensOn(monday.plusDays(14)))
  }

  @Test
  fun next_is_the_first_commitment_that_has_not_started() {
    val schedule = commitments(listOf(lecture))
    assertEquals(at(monday, 9), schedule.next(at(monday, 8))!!.start.toInstant())
    assertEquals(at(monday.plusDays(2), 9), schedule.next(at(monday, 9, 30))!!.start.toInstant())
  }

  @Test
  fun a_sooner_calendar_appointment_comes_first() {
    val dentist = Commitment.fromCalendar(occurrence("d1", "Dentist", at(monday.plusDays(1), 8), 60), EventType.Appointment, zone)!!
    val next = commitments(listOf(lecture), listOf(dentist)).next(at(monday, 10))!!
    assertEquals("Dentist", next.title)
    assertEquals(CommitmentSource.Calendar, next.source)
  }

  @Test
  fun only_timed_classes_shifts_appointments_and_exams_from_calendars_are_commitments() {
    val start = at(monday, 18)
    assertNull(Commitment.fromCalendar(occurrence("a", "Paper 2", start, 0), EventType.Deadline, zone))
    assertNull(Commitment.fromCalendar(occurrence("b", "Lunch with Sam", start, 60), EventType.Event, zone))
    assertNull(Commitment.fromCalendar(occurrence("c", "Office closed", start, 0, allDay = true), EventType.Shift, zone))
    for (type in listOf(EventType.Class, EventType.Shift, EventType.Appointment, EventType.Exam)) {
      assertEquals(type, Commitment.fromCalendar(occurrence("d", "Thing", start, 60), type, zone)!!.type)
    }
  }

  @Test
  fun a_calendar_event_that_is_the_same_class_replaces_the_entry_on_its_day() {
    val fromCalendar = Commitment.fromCalendar(occurrence("l1", "CS 220 Lecture", at(monday, 9, 5), 50), EventType.Class, zone)!!
    val schedule = commitments(listOf(lecture), listOf(fromCalendar))

    assertEquals(listOf("CS 220 Lecture"), schedule.on(monday).map { it.title })
    assertEquals(listOf("CS 220"), schedule.on(monday.plusDays(2)).map { it.title })
    assertTrue(schedule.sameAsEntry(lecture, fromCalendar))
  }

  @Test
  fun a_matching_group_or_title_counts_as_the_same_but_a_different_time_does_not() {
    val byGroup = Commitment.fromCalendar(occurrence("g", "Lecture", at(monday, 9), 50, group = "CS 220-01 Fall 2026"), EventType.Class, zone)!!
    assertEquals(1, commitments(listOf(lecture), listOf(byGroup)).on(monday).size)

    val soccer = ScheduleEntry("entry-2", "Soccer practice", EventType.Event, setOf(SATURDAY), LocalTime.of(10, 0), LocalTime.of(11, 30))
    val saturday = monday.plusDays(5)
    val sameTitle = Commitment.fromCalendar(occurrence("s", "Soccer Practice!", at(saturday, 10), 90), EventType.Appointment, zone)!!
    assertEquals(1, commitments(listOf(soccer), listOf(sameTitle)).on(saturday).size)

    val later = Commitment.fromCalendar(occurrence("l2", "CS 220 Lecture", at(monday, 9, 15), 50), EventType.Class, zone)!!
    assertEquals(2, commitments(listOf(lecture), listOf(later)).on(monday).size)

    val other = Commitment.fromCalendar(occurrence("o", "MATH 221 Lecture", at(monday, 9), 50), EventType.Class, zone)!!
    assertEquals(2, commitments(listOf(lecture), listOf(other)).on(monday).size)
  }

  @Test
  fun busy_during_a_commitment_including_one_past_midnight() {
    val night = ScheduleEntry("entry-3", "Night shift", EventType.Shift, setOf(TUESDAY), LocalTime.of(22, 0), LocalTime.of(6, 0))
    val schedule = commitments(listOf(lecture, night))
    assertTrue(schedule.isBusy(at(monday, 9, 10)))
    assertFalse(schedule.isBusy(at(monday, 9, 50)))
    assertTrue(schedule.isBusy(at(monday.plusDays(2), 2)))
    assertFalse(schedule.isBusy(at(monday.plusDays(2), 6, 30)))
  }

  @Test
  fun first_for_bedtime_skips_what_does_not_plan_the_night() {
    val run = ScheduleEntry("entry-4", "Morning run", EventType.Event, setOf(MONDAY), LocalTime.of(7, 0), LocalTime.of(7, 30))
    val schedule = commitments(listOf(lecture, run))
    assertFalse(run.planNight)
    assertEquals("Morning run", schedule.firstOn(monday)!!.title)
    assertEquals("CS 220", schedule.firstOn(monday, planNightOnly = true)!!.title)
  }

  @Test
  fun leave_by_is_the_start_less_the_way_there() {
    val first = commitments(listOf(lecture)).firstOn(monday)!!
    assertEquals(at(monday, 8, 40), first.leaveBy!!.toInstant())
    assertNull(first.copy(leaveAlerts = false).leaveBy)
  }

  @Test
  fun nothing_at_all_has_no_next() {
    assertNull(commitments(emptyList()).next(at(monday, 8)))
    val past = Commitment.fromCalendar(occurrence("p", "Haircut", at(monday, 7), 30), EventType.Appointment, zone)!!
    assertNull(commitments(emptyList(), listOf(past)).next(at(monday, 8)))
  }
}
