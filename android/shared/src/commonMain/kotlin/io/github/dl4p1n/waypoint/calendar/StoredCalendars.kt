package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessCalendar
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/*
 * The Android app's core/calendar/StoredCalendars.kt, ported to kotlinx-datetime for both phones. It sits in its own
 * package (not core.calendar, which the Android app's own copies share) so the two never clash while Android keeps
 * its copy.
 */

/**
 * A calendar link as the app keeps it, without its link: that stays on the device that reads it
 * (docs/design/general-calendar-plan.md 2.8). [usually] is the "Most events here are..." type, also used when the guesser is
 * unsure.
 */
data class CalendarInfo(
  val id: Long,
  val uid: String,
  val name: String,
  val host: String,
  val usually: EventType? = null,
  val travelMinutes: Int = 0,
  val reminders: Boolean = true,
  val leaveAlerts: Boolean = false,
  val position: Int = 0,
) {
  fun forGuesser() = GuessCalendar(name, host, usually)
}

/**
 * One stored occurrence of a calendar event with its type. Timed: [start] and [end] are instants and [date] the
 * start's local date. All-day: [start] and [end] are null and [endDate] is the day after the last day.
 */
data class StoredOccurrence(
  val id: Long,
  val calendarId: Long,
  val eventUid: String,
  val occurrence: String,
  val title: String,
  val group: String?,
  val allDay: Boolean,
  val start: Instant?,
  val end: Instant?,
  val date: LocalDate,
  val endDate: LocalDate?,
  val location: String?,
  val repeats: Boolean,
  val type: EventType,
  val done: Boolean = false,
  /** The guesser's top type, its confidence and where [type] came from. */
  val guess: EventType = type,
  val confidence: Int = 100,
  val typeSource: TypeSource = TypeSource.Guess,
  /** A correction hides its series: it's nowhere on To do or Week and gets no reminders or Time to leave. */
  val hidden: Boolean = false,
  /** The typed item this event shows as (plan 2.5), or null when it shows as itself. */
  val matchedItemId: Long? = null,
  /** Remind me before from the series' rule (else its title rule), which replaces the type's own reminders. */
  val remindBefore: Int? = null,
) {
  /** Shown as the typed item it matched, so To do and Week show one row. */
  val shownAsItem: Boolean get() = matchedItemId != null

  private val series get() = "$calendarId:$eventUid"

  /** The last day an all-day occurrence covers, or its one day. */
  val lastDay: LocalDate get() = if (allDay && endDate != null && endDate > date) endDate.minus(1, DateTimeUnit.DAY) else date

  /** The days an all-day occurrence covers, or its one day. */
  fun days(): List<LocalDate> {
    val last = lastDay
    return generateSequence(date) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it <= last }.toList()
  }

  /**
   * This occurrence as a commitment, or null when it isn't one: all-day, or a Deadline or plain Event (plan 2.6).
   * A work shift has no way there and never gets Time to leave: the user works from home. A hidden series is never one. One shown as a
   * typed item stays a commitment, for bedtime and the top bar, but brings no Time to leave of its own: the typed item
   * stands in for it and has its own reminders, so one thing never alerts twice. A commitment holds instants, so
   * unlike Android's this needs no zone.
   */
  fun toCommitment(calendar: CalendarInfo?): Commitment? {
    if (hidden || allDay || type !in Commitment.calendarTypes) return null
    val start = start ?: return null
    val travel = if (type == EventType.Shift) 0 else calendar?.travelMinutes ?: 0
    val leave = calendar?.leaveAlerts == true && travel > 0 && !shownAsItem
    return Commitment(
      start = start,
      end = end ?: start,
      title = title,
      type = type,
      source = CommitmentSource.Calendar,
      ref = "$REF_PREFIX$id",
      place = location,
      group = group,
      travelMinutes = travel,
      leaveAlerts = leave,
      planNight = true,
      series = series,
      occurrence = occurrence,
      done = done,
      shownAsItem = shownAsItem,
    )
  }

  /**
   * This occurrence when it's a timed plain event that isn't hidden, or null: not a commitment by itself, but what a
   * regular schedule entry can be the same as (plan 2.5), so the entry shows once, as the calendar has it.
   */
  fun toPlainEvent(): Commitment? {
    if (hidden || allDay || type != EventType.Event) return null
    val start = start ?: return null
    return Commitment(start = start, end = end ?: start, title = title, type = type, source = CommitmentSource.Calendar, ref = "$REF_PREFIX$id", place = location, group = group, planNight = false, series = series, occurrence = occurrence, done = done)
  }

  companion object {
    const val REF_PREFIX = "calendar:"
  }
}
