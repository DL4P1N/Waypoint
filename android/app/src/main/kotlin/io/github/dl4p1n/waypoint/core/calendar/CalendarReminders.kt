package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.Formats
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * One reminder for a calendar event. [key] is the same on every check, so each is shown once; [group] is the event's,
 * so a later reminder for it replaces an earlier one. [gotIt] puts Got it on the notification.
 */
data class CalendarReminder(val occurrenceId: Long, val key: String, val at: Instant, val until: Instant, val title: String, val text: String, val gotIt: Boolean) {
  val group: String get() = key.substringBeforeLast('/')
}

/**
 * Reminders for calendar events by their type (docs/general-calendar-plan.md 2.7), as the PC's
 * ReminderPlan.ForCalendarEvent:
 * - Deadline: 7:00 PM the evening before.
 * - Exam: 1 day before and 45 minutes before, with Got it.
 * - Appointment: 7:00 PM the evening before ("Tomorrow: Dentist at 2:00 PM"), then Time to leave when its calendar has
 *   Time to leave on and minutes to get there (the leave alerts do that), else 30 minutes before. With Got it.
 * - Class, Work shift and Event: none here. Classes get only Time to leave; a work shift never does.
 *
 * None for a calendar with Reminders off, a hidden series, a done occurrence, one shown as a typed item, or a guess
 * under the threshold when the calendar has no Usually type to fall back on.
 */
object CalendarReminders {
  val EVENING_BEFORE: LocalTime = LocalTime.of(19, 0)
  val EXAM_LEADS: List<Duration> = listOf(Duration.ofDays(1), Duration.ofMinutes(45))
  val APPOINTMENT_LEAD: Duration = Duration.ofMinutes(30)

  /** Whether an occurrence may get reminders at all. */
  fun reminds(o: StoredOccurrence, calendar: CalendarInfo?, threshold: Int): Boolean {
    if (calendar == null || !calendar.reminders) return false
    if (o.hidden || o.done || o.shownAsItem) return false
    if (o.typeSource == TypeSource.Guess && o.confidence < threshold && calendar.usually == null) return false
    return true
  }

  /** Every reminder of one occurrence, past ones too, soonest first. Each is before the event starts. */
  fun plan(o: StoredOccurrence, calendar: CalendarInfo?, zone: ZoneId, threshold: Int): List<CalendarReminder> {
    if (!reminds(o, calendar, threshold)) return emptyList()
    val start = o.start?.atZone(zone)
    val due = start ?: o.date.atStartOfDay(zone)
    val evening = o.date.minusDays(1).atTime(EVENING_BEFORE).atZone(zone).toInstant()
    val time = start?.let { Formats.time(it.toLocalTime()) }
    val ref = "${StoredOccurrence.REF_PREFIX}${o.id}@${due.toInstant()}"
    fun r(n: Int, at: Instant, text: String, gotIt: Boolean) = CalendarReminder(o.id, "$ref/$n", at, due.toInstant(), o.title, text, gotIt)
    val planned =
      when (o.type) {
        EventType.Deadline -> listOf(r(0, evening, if (time != null) "Due tomorrow at $time" else "Due tomorrow", false))
        EventType.Exam -> {
          if (start == null) emptyList()
          else listOf(r(0, start.minus(EXAM_LEADS[0]).toInstant(), "Tomorrow at $time", true), r(1, start.minus(EXAM_LEADS[1]).toInstant(), "Starts at $time", true))
        }
        EventType.Appointment -> {
          if (start == null) emptyList()
          else {
            val leave = calendar!!.leaveAlerts && calendar.travelMinutes > 0
            listOfNotNull(
              r(0, evening, "Tomorrow: ${o.title} at $time", true),
              if (leave) null else r(1, start.minus(APPOINTMENT_LEAD).toInstant(), "Starts at $time", true),
            )
          }
        }
        EventType.Class, EventType.Shift, EventType.Event -> emptyList()
      }
    return planned.filter { it.at.isBefore(it.until) }.distinctBy { it.at }.sortedBy { it.at }
  }

  fun planAll(occurrences: List<StoredOccurrence>, calendars: Map<Long, CalendarInfo>, zone: ZoneId, threshold: Int): List<CalendarReminder> =
    occurrences.flatMap { plan(it, calendars[it.calendarId], zone, threshold) }

  /**
   * What to show now: for each event that hasn't started, its latest reminder that's due and not yet [sent]. An
   * earlier one that was missed isn't shown once a later one is due.
   */
  fun due(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): List<CalendarReminder> =
    reminders
      .filter { !it.at.isAfter(now) && it.until.isAfter(now) }
      .groupBy { it.group }
      .mapNotNull { (_, list) -> list.maxByOrNull { it.at } }
      .filter { it.key !in sent }

  /** When the next reminder after [now] is due, for the alarm. */
  fun nextAt(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): Instant? =
    reminders.filter { it.at.isAfter(now) && it.key !in sent }.minOfOrNull { it.at }
}
