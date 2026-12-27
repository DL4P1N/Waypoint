package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek.MONDAY
import kotlinx.datetime.DayOfWeek.SATURDAY
import kotlinx.datetime.DayOfWeek.TUESDAY
import kotlinx.datetime.DayOfWeek.WEDNESDAY
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** The Android app's CommitmentsTest, on both phones. Made-up schedules. Dec 7 2026 is a Monday. */
class CommitmentsTest {
  private val zone = TimeZone.of("America/Chicago")
  private val monday = LocalDate(2026, 12, 7)

  private fun LocalDate.days(n: Int) = plus(n, DateTimeUnit.DAY)

  private val lecture =
    ScheduleEntry(
      id = "entry-1", name = "CS 220", type = EventType.Class, days = setOf(MONDAY, WEDNESDAY),
      start = LocalTime(9, 0), end = LocalTime(9, 50), place = "ABC 100", travelMinutes = 20,
    )

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = LocalDateTime(date, LocalTime(hour, minute)).toInstant(zone)

  private fun occurrence(uid: String, title: String, start: Instant, minutes: Int, group: String? = null, allDay: Boolean = false) =
    CalendarOccurrence(
      uid = uid, occurrence = "", title = title, group = group, summary = title, allDay = allDay,
      start = if (allDay) null else start, end = if (allDay) null else start + minutes.minutes,
      date = start.toLocalDateTime(zone).date, endDate = null, location = null, description = null, repeats = false, rrule = null,
    )

  private fun commitments(entries: List<ScheduleEntry>, calendar: List<Commitment> = emptyList()) = Commitments(entries, calendar, zone, SharedFiles.rules)

  @Test
  fun aClassTheCalendarMovedIsStillTheTypedClassWithItsTimeToLeave() {
    fun lectureAt(id: Long, start: Instant, key: String) =
      Commitment(start, start + 50.minutes, "CS 220 Lecture", EventType.Class, CommitmentSource.Calendar, "calendar:$id", series = "1:cs220", occurrence = key)
    val tuesday = monday.days(1)
    // The series is written in UTC: 9:00 in Chicago is 15:00Z in December. Monday's meeting was moved to Tuesday at 8.
    val moved = lectureAt(2, at(tuesday, 8), "20261207T150000Z")
    val all = commitments(listOf(lecture), listOf(lectureAt(1, at(monday.days(-7), 9), "20261130T150000Z"), moved, lectureAt(3, at(monday.days(7), 9), "20261214T150000Z")))

    assertEquals(emptyList(), all.on(monday))
    // The same feed under a second calendar link has the moved meeting twice. It's still one class.
    val twice = commitments(listOf(lecture), listOf(lectureAt(1, at(monday.days(-7), 9), "20261130T150000Z"), moved, moved.copy(ref = "calendar:12", series = "2:cs220")))
    assertEquals(listOf("entry-1"), twice.on(tuesday).map { it.entryId })
    val only = all.on(tuesday).single()
    assertEquals(Triple("CS 220 Lecture", at(tuesday, 8), "entry-1"), Triple(only.title, only.start, only.entryId))
    assertEquals(at(tuesday, 7, 40), only.leaveBy)
    assertEquals(listOf(LeaveStage.Warning, LeaveStage.LeaveNow), TimeToLeave.stages(all.on(tuesday)).map { it.stage })
    assertEquals(at(tuesday, 8), all.next(at(monday, 7))?.start)

    // Written on the series' own wall clock, the key reads in the phone's zone.
    val wall = commitments(listOf(lecture), listOf(lectureAt(1, at(monday.days(-7), 9), "20261130T090000"), moved.copy(occurrence = "20261207T090000"), lectureAt(3, at(monday.days(7), 9), "20261214T090000")))
    assertEquals("entry-1", wall.on(tuesday).single().entryId)
    // A one-off event, or a key that can't be read, is nobody's moved class.
    for (key in listOf(null, "", "20261207", "made up")) {
      val plain = commitments(listOf(lecture), listOf(lectureAt(1, at(monday.days(-7), 9), "20261130T090000"), moved.copy(occurrence = key), lectureAt(3, at(monday.days(7), 9), "20261214T090000")))
      assertEquals(null, plain.on(tuesday).single().entryId, "key $key")
    }
  }

  @Test
  fun anEntryHappensOnItsDaysBetweenItsFirstAndLastDay() {
    val term = lecture.copy(startsOn = monday, endsOn = monday.days(9), skipDates = setOf(monday.days(7)))
    assertTrue(term.happensOn(monday))
    assertFalse(term.happensOn(monday.days(1)))
    assertFalse(term.happensOn(monday.minus(7, DateTimeUnit.DAY)))
    assertFalse(term.happensOn(monday.days(7)))
    assertTrue(term.happensOn(monday.days(9)))
    assertFalse(term.happensOn(monday.days(14)))
  }

  @Test
  fun nextIsTheFirstCommitmentThatHasNotStarted() {
    val schedule = commitments(listOf(lecture))
    assertEquals(at(monday, 9), schedule.next(at(monday, 8))!!.start)
    assertEquals(at(monday.days(2), 9), schedule.next(at(monday, 9, 30))!!.start)
  }

  @Test
  fun aSoonerCalendarAppointmentComesFirst() {
    val dentist = Commitment.fromCalendar(occurrence("d1", "Dentist", at(monday.days(1), 8), 60), EventType.Appointment)!!
    val next = commitments(listOf(lecture), listOf(dentist)).next(at(monday, 10))!!
    assertEquals("Dentist", next.title)
    assertEquals(CommitmentSource.Calendar, next.source)
  }

  @Test
  fun onlyTimedClassesShiftsAppointmentsAndExamsFromCalendarsAreCommitments() {
    val start = at(monday, 18)
    assertNull(Commitment.fromCalendar(occurrence("a", "Paper 2", start, 0), EventType.Deadline))
    assertNull(Commitment.fromCalendar(occurrence("b", "Lunch with Sam", start, 60), EventType.Event))
    assertNull(Commitment.fromCalendar(occurrence("c", "Office closed", start, 0, allDay = true), EventType.Shift))
    for (type in listOf(EventType.Class, EventType.Shift, EventType.Appointment, EventType.Exam)) {
      assertEquals(type, Commitment.fromCalendar(occurrence("d", "Thing", start, 60), type)!!.type)
    }
  }

  @Test
  fun aCalendarEventThatIsTheSameClassReplacesTheEntryOnItsDay() {
    val fromCalendar = Commitment.fromCalendar(occurrence("l1", "CS 220 Lecture", at(monday, 9, 5), 50), EventType.Class)!!
    val schedule = commitments(listOf(lecture), listOf(fromCalendar))
    assertEquals(listOf("CS 220 Lecture"), schedule.on(monday).map { it.title })
    assertEquals(listOf("CS 220"), schedule.on(monday.days(2)).map { it.title })
    assertTrue(schedule.sameAsEntry(lecture, fromCalendar))
  }

  @Test
  fun aMatchingGroupOrTitleCountsAsTheSameWhenTheTimesOverlapOrStartClose() {
    val byGroup = Commitment.fromCalendar(occurrence("g", "Lecture", at(monday, 9), 50, group = "CS 220-01 Fall 2026"), EventType.Class)!!
    assertEquals(1, commitments(listOf(lecture), listOf(byGroup)).on(monday).size)

    val soccer = ScheduleEntry("entry-2", "Soccer practice", EventType.Event, setOf(SATURDAY), LocalTime(10, 0), LocalTime(11, 30))
    val saturday = monday.days(5)
    val sameTitle = Commitment.fromCalendar(occurrence("s", "Soccer Practice!", at(saturday, 10), 90), EventType.Appointment)!!
    assertEquals(1, commitments(listOf(soccer), listOf(sameTitle)).on(saturday).size)

    // A quarter of an hour later still overlaps, so it's the same class; one after it ends is another meeting.
    val later = Commitment.fromCalendar(occurrence("l2", "CS 220 Lecture", at(monday, 9, 15), 50), EventType.Class)!!
    assertEquals(listOf("CS 220 Lecture"), commitments(listOf(lecture), listOf(later)).on(monday).map { it.title })
    val afternoon = Commitment.fromCalendar(occurrence("l3", "CS 220 Lecture", at(monday, 14), 50), EventType.Class)!!
    assertEquals(2, commitments(listOf(lecture), listOf(afternoon)).on(monday).size)

    val other = Commitment.fromCalendar(occurrence("o", "MATH 221 Lecture", at(monday, 9), 50), EventType.Class)!!
    assertEquals(2, commitments(listOf(lecture), listOf(other)).on(monday).size)
  }

  @Test
  fun busyDuringACommitmentIncludingOnePastMidnight() {
    val night = ScheduleEntry("entry-3", "Night shift", EventType.Shift, setOf(TUESDAY), LocalTime(22, 0), LocalTime(6, 0))
    val schedule = commitments(listOf(lecture, night))
    assertTrue(schedule.isBusy(at(monday, 9, 10)))
    assertFalse(schedule.isBusy(at(monday, 9, 50)))
    assertTrue(schedule.isBusy(at(monday.days(2), 2)))
    assertFalse(schedule.isBusy(at(monday.days(2), 6, 30)))
  }

  @Test
  fun firstForBedtimeSkipsWhatDoesNotPlanTheNight() {
    val run = ScheduleEntry("entry-4", "Morning run", EventType.Event, setOf(MONDAY), LocalTime(7, 0), LocalTime(7, 30))
    val schedule = commitments(listOf(lecture, run))
    assertFalse(run.planNight)
    assertEquals("Morning run", schedule.firstOn(monday)!!.title)
    assertEquals("CS 220", schedule.firstOn(monday, planNightOnly = true)!!.title)
  }

  @Test
  fun aCalendarEventTheUserCheckedOffCountsForNothingAndTheTypedClassStaysAway() {
    val calendar = CalendarInfo(3, "c3", "Made-up school", "calendar.example.com", travelMinutes = 15, leaveAlerts = true)
    fun stored(id: Long, title: String, type: EventType, hour: Int, done: Boolean) =
      StoredOccurrence(
        id = id, calendarId = 3, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = false,
        start = at(monday, hour), end = at(monday, hour) + 50.minutes, date = monday, endDate = null, location = null, repeats = false, type = type, done = done,
      )
    fun schedule(done: Boolean) =
      Commitments.of(listOf(lecture), listOf(stored(1, "CS 220 Lecture", EventType.Class, 9, done), stored(2, "Made-up dentist", EventType.Appointment, 14, done)), mapOf(3L to calendar), zone, Regex(SharedFiles.rules.courseCode.pattern))

    val on = schedule(done = false)
    assertEquals(listOf("CS 220 Lecture", "Made-up dentist"), on.on(monday).map { it.title })
    assertTrue(on.isBusy(at(monday, 9, 30)))

    // Checked off, as on the PC: not busy, not what bedtime plans around, no Time to leave, not next, and the typed class doesn't fill in.
    val off = schedule(done = true)
    assertEquals(emptyList(), off.on(monday))
    assertFalse(off.isBusy(at(monday, 9, 30)))
    assertFalse(off.isBusy(at(monday, 14, 30)))
    assertNull(off.firstOn(monday, planNightOnly = true))
    assertEquals(emptyList(), TimeToLeave.stages(TimeToLeave.upcoming(off, monday)).filter { it.commitment.start < at(monday.days(1), 0) })
    assertEquals(at(monday.days(2), 9), off.next(at(monday, 7))?.start)
    // Week still draws them, crossed out.
    assertEquals(listOf("CS 220 Lecture", "Made-up dentist"), off.on(monday, withDone = true).map { it.title })
    assertTrue(off.on(monday, withDone = true).all { it.done })
  }

  @Test
  fun leaveByIsTheStartLessTheWayThere() {
    val first = commitments(listOf(lecture)).firstOn(monday)!!
    assertEquals(at(monday, 8, 40), first.leaveBy)
    assertNull(first.copy(leaveAlerts = false).leaveBy)
  }

  @Test
  fun nothingAtAllHasNoNext() {
    assertNull(commitments(emptyList()).next(at(monday, 8)))
    val past = Commitment.fromCalendar(occurrence("p", "Haircut", at(monday, 7), 30), EventType.Appointment)!!
    assertNull(commitments(emptyList(), listOf(past)).next(at(monday, 8)))
  }

  @Test
  fun aStoredOccurrenceIsACommitmentOnlyWhenItCounts() {
    val calendar = CalendarInfo(3, "c3", "Made-up clinic", "calendar.example.com", travelMinutes = 15, leaveAlerts = true)
    val start = at(monday, 15)
    fun stored(type: EventType, allDay: Boolean = false, hidden: Boolean = false, matched: Long? = null) =
      StoredOccurrence(
        id = 7, calendarId = 3, eventUid = "u7", occurrence = "", title = "Checkup", group = null, allDay = allDay,
        start = if (allDay) null else start, end = if (allDay) null else start + 30.minutes, date = monday, endDate = null,
        location = "Made-up clinic", repeats = false, type = type, hidden = hidden, matchedItemId = matched,
      )

    val checkup = stored(EventType.Appointment).toCommitment(calendar)!!
    assertEquals("calendar:7", checkup.ref)
    assertEquals(at(monday, 14, 45), checkup.leaveBy)
    assertNull(stored(EventType.Deadline).toCommitment(calendar))
    assertNull(stored(EventType.Appointment, allDay = true).toCommitment(calendar))
    assertNull(stored(EventType.Appointment, hidden = true).toCommitment(calendar))
    // A shift, and an event that shows as a typed item, bring no Time to leave.
    assertNull(stored(EventType.Shift).toCommitment(calendar)!!.leaveBy)
    assertNull(stored(EventType.Appointment, matched = 4).toCommitment(calendar)!!.leaveBy)
  }

  @Test
  fun allDayOccurrencesCoverEachOfTheirDays() {
    val trip =
      StoredOccurrence(
        id = 1, calendarId = 1, eventUid = "t", occurrence = "", title = "Made-up trip", group = null, allDay = true, start = null, end = null,
        date = monday, endDate = monday.days(3), location = null, repeats = false, type = EventType.Event,
      )
    assertEquals(listOf(monday, monday.days(1), monday.days(2)), trip.days())
    assertEquals(listOf(monday), trip.copy(endDate = null).days())
  }
}
