package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.calendar.toEntry
import io.github.dl4p1n.waypoint.calendar.toInfo
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * [EveningCalendar] from the shared database, so bedtime and the briefing follow the schedule on a phone that uses the
 * shared code (the iPhone): the regular schedule and the calendars' stored occurrences (which reach the iPhone from the
 * PC through sync), joined by [Commitments] as the Android app's ScheduleRepository joins them for its
 * EveningRepository. The first commitment that plans the night sets the morning, and the day's classes and
 * the rest of what the regular schedule has go in the briefing ([briefingOn]). Typed items aren't commitments here, as on Android.
 *
 * [courseCode] tells a regular class and the same class in a calendar apart: the shared rules' pattern
 * (shared/calendar/runtime/rules.json, checked against it in StoredEveningCalendarTest), so the phone needn't read the
 * rules file. Each look reads a day either side, so an event that crosses midnight in [TimeZone] isn't lost, and the
 * weeks either side that tell whether a calendar canceled or moved a class that day ([Commitments.LOOK_DAYS]).
 */
class StoredEveningCalendar(private val db: WaypointDatabase, private val courseCode: Regex = Regex(COURSE_CODE)) : EveningCalendar {
  override suspend fun firstMorning(day: LocalDate, zone: TimeZone): MorningCommitment? =
    commitments(day, day, zone).firstOn(day, planNightOnly = true)?.let { MorningCommitment.of(it.start, it.title, it.travelMinutes, zone) }

  override suspend fun firstMornings(days: List<LocalDate>, zone: TimeZone): Map<LocalDate, MorningCommitment?> {
    if (days.isEmpty()) return emptyMap()
    val commitments = commitments(days.min(), days.max(), zone)
    return days.associateWith { day -> commitments.firstOn(day, planNightOnly = true)?.let { MorningCommitment.of(it.start, it.title, it.travelMinutes, zone) } }
  }

  override suspend fun classesOn(day: LocalDate, zone: TimeZone): List<BriefingClass> = commitments(day, day, zone).briefingOn(day, zone)

  override suspend fun busyOn(day: LocalDate, zone: TimeZone): List<BusyTime> = commitments(day, day, zone).busyOn(day, zone)

  /** The regular schedule and the stored occurrences from [first] to [last], joined. Time to leave reads it too. */
  suspend fun commitments(first: LocalDate, last: LocalDate, zone: TimeZone): Commitments {
    val entries = db.regularSchedule().active().mapNotNull { it.toEntry() }
    val calendars = db.calendars().active().map { it.toInfo() }.associateBy { it.id }
    val around = Commitments.LOOK_DAYS + 1L
    val occurrences = db.calendars().occurrencesBetween(first.minusDays(around).toString(), last.plusDays(around).toString()).map { it.toStored() }
    return Commitments.of(entries, occurrences, calendars, zone, courseCode)
  }

  companion object {
    /** The shared rules' course code (rules.json's courseCode.pattern): "CS 220", "MATH-1010", "BIO101L". */
    const val COURSE_CODE = "\\b[A-Z]{2,5}[ -]?[0-9]{3,4}[A-Z]?\\b"
  }
}

/**
 * A day for the briefing, as the PC's: what the regular schedule has that day, a class for the Class line and anything
 * else (a shift, a weekly appointment) for Also on your schedule, and the classes only a calendar has, for the Class
 * line too. One that shows as a typed item is listed with the open items ([BriefingItems]), as a calendar's appointments and exams are. An entry a calendar also has is listed as the calendar
 * has it that day, and not at all on a day the calendar canceled or moved it.
 */
fun Commitments.briefingOn(day: LocalDate, zone: TimeZone): List<BriefingClass> =
  on(day)
    .filter { it.source == CommitmentSource.Regular || it.entryId != null || (it.type == EventType.Class && !it.shownAsItem) }
    .map {
      val occurrence = if (it.entryId != null) it.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLongOrNull() else null
      BriefingClass(it.title, it.start.toLocalDateTime(zone).time, it.type, occurrence)
    }

/** A day's commitments as the time they take, with the way there and back. */
fun Commitments.busyOn(day: LocalDate, zone: TimeZone): List<BusyTime> =
  on(day).map { BusyTime(it.start.minus(it.travelMinutes.minutes).toLocalDateTime(zone), it.end.plus(it.travelMinutes.minutes).toLocalDateTime(zone)) }
