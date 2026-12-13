package io.github.dl4p1n.waypoint.core.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A calendar link as the app keeps it, without its link: that stays in its own file (docs/general-calendar-plan.md
 * 2.8). [usually] is the "Most events here are..." type, also used when the guesser is unsure.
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

  /** The days an all-day occurrence covers, or its one day. */
  fun days(): List<LocalDate> {
    val last = if (allDay && endDate != null && endDate.isAfter(date)) endDate.minusDays(1) else date
    return generateSequence(date) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
  }

  /**
   * This occurrence as a commitment, or null when it isn't one: all-day, or a Deadline or plain Event (plan 2.6).
   * A work shift never gets Time to leave: the user works from home. A hidden series is never one. One shown as a
   * typed item stays a commitment, for bedtime and the top bar, but brings no Time to leave of its own: the typed item
   * stands in for it and has its own reminders, so one thing never alerts twice.
   */
  fun toCommitment(zone: ZoneId, calendar: CalendarInfo?): Commitment? {
    if (hidden || allDay || type !in Commitment.calendarTypes) return null
    val start = start ?: return null
    val travel = calendar?.travelMinutes ?: 0
    val leave = calendar?.leaveAlerts == true && travel > 0 && type != EventType.Shift && !shownAsItem
    return Commitment(
      start = start.atZone(zone),
      end = (end ?: start).atZone(zone),
      title = title,
      type = type,
      source = CommitmentSource.Calendar,
      ref = "$REF_PREFIX$id",
      place = location,
      group = group,
      travelMinutes = travel,
      leaveAlerts = leave,
      planNight = true,
    )
  }

  companion object {
    const val REF_PREFIX = "calendar:"
  }
}
