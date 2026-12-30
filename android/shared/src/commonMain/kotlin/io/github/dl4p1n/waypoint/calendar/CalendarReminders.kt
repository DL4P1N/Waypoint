package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SeriesRules
import io.github.dl4p1n.waypoint.core.calendar.TypeRule
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/*
 * The Android app's core/calendar/CalendarReminders.kt, ported to kotlinx-datetime for both phones, in its own package
 * so it never clashes with Android's copy. Same timing and words. Android's keys also name the Remind me before choice,
 * since it keeps what it has shown; the iPhone sets only what's still ahead, so a new choice just replaces the old one.
 */

/**
 * One reminder for a calendar event. [key] is the same on every check, so each is shown once; [group] is the event's,
 * so a later reminder for it replaces an earlier one. [gotIt] puts Got it on the notification.
 */
data class CalendarReminder(val occurrenceId: Long, val key: String, val at: Instant, val until: Instant, val title: String, val text: String, val gotIt: Boolean) {
  val group: String get() = key.substringBeforeLast('/')
}

/**
 * Reminders for calendar events by their type (docs/design/general-calendar-plan.md 2.7), as the PC's
 * ReminderPlan.ForCalendarEvent:
 * - Deadline: 7:00 PM the evening before.
 * - Exam: 1 day before and 45 minutes before, with Got it.
 * - Appointment: 7:00 PM the evening before ("Tomorrow: Dentist at 2:00 PM"), then Time to leave when its calendar has
 *   Time to leave on and minutes to get there (on a phone that shows Time to leave), else 30 minutes before. With Got it.
 * - Class, Work shift and Event: none here. Classes get only Time to leave; a work shift never does.
 *
 * None for a calendar with Reminders off, a hidden series, a done occurrence, one shown as a typed item, or a guess
 * under the threshold when the calendar has no Usually type to fall back on.
 *
 * Remind me before (plan 2.7) replaces all of that for its series, whatever the type: one reminder that many minutes
 * before it starts, or at 7:00 PM the evening before (always, for an all-day event). The unsure-guess rule doesn't
 * apply once the user asked for it.
 */
object CalendarReminders {
  val EVENING_BEFORE: LocalTime = LocalTime(19, 0)
  val EXAM_LEADS: List<Duration> = listOf(1.days, 45.minutes)
  val APPOINTMENT_LEAD: Duration = 30.minutes

  /** The number in a Remind me before reminder's key, apart from the type's own. */
  private const val CHOSEN = 9

  /** Whether an occurrence may get reminders at all. */
  fun reminds(o: StoredOccurrence, calendar: CalendarInfo?, threshold: Int): Boolean {
    if (calendar == null || !calendar.reminders) return false
    if (o.hidden || o.done || o.shownAsItem) return false
    if (o.remindBefore == null && o.typeSource == TypeSource.Guess && o.confidence < threshold && calendar.usually == null) return false
    return true
  }

  /** The live Remind me before for an occurrence: its series rule's ([SeriesRules]), else its title rule's. Null when neither has one. [rules] are all the calendar's live ones. */
  fun remindBefore(eventUid: String, title: String, rules: List<TypeRule>, stem: (String) -> String): Int? {
    val key = SeriesRules.keyFor(eventUid) { uid -> rules.any { it.scope == TypeRuleScope.Series && it.key == uid } }
    rules.firstOrNull { it.scope == TypeRuleScope.Series && it.key == key && it.remindBefore != null }?.let { return it.remindBefore }
    val s = stem(title)
    return rules.firstOrNull { it.scope == TypeRuleScope.Title && it.key == s && it.remindBefore != null }?.remindBefore
  }

  /**
   * Every reminder of one occurrence, past ones too, soonest first. Each is before the event starts. [leaveAlerts] says
   * whether this phone shows Time to leave; one that doesn't keeps an appointment's 30 minutes before.
   * [leaveFromSchedule] says the occurrence stands in for a regular schedule entry that has Time to leave
   * ([TimeToLeave.scheduleLeaves]): that is its alert for getting there, so the appointment keeps only the evening
   * before, as when its calendar has Time to leave.
   */
  fun plan(o: StoredOccurrence, calendar: CalendarInfo?, zone: TimeZone, threshold: Int, leaveAlerts: Boolean = true, leaveFromSchedule: Boolean = false): List<CalendarReminder> {
    if (!reminds(o, calendar, threshold)) return emptyList()
    val start = o.start
    val due = start ?: o.date.atStartOfDayIn(zone)
    val eveningAt = o.date.minus(1, DateTimeUnit.DAY).atTime(EVENING_BEFORE).toInstant(zone)
    val time = start?.let { TodoWords.time(it.toLocalDateTime(zone).time) }
    val ref = "${StoredOccurrence.REF_PREFIX}${o.id}@$due"
    fun r(n: Int, at: Instant, text: String, gotIt: Boolean) = CalendarReminder(o.id, "$ref/$n", at, due, o.title, text, gotIt)
    val chosen = o.remindBefore
    val planned =
      if (chosen != null) {
        val evening = chosen == CalendarCorrections.EVENING_BEFORE || start == null
        val at = if (evening) eveningAt else start!! - chosen.minutes
        val text =
          when {
            o.type == EventType.Deadline -> if (evening) (if (time != null) "Due tomorrow at $time" else "Due tomorrow") else "Due at $time"
            evening -> if (time != null) "Tomorrow at $time" else "Tomorrow"
            else -> "Starts at $time"
          }
        listOf(r(CHOSEN, at, text, true))
      } else when (o.type) {
        EventType.Deadline -> listOf(r(0, eveningAt, if (time != null) "Due tomorrow at $time" else "Due tomorrow", false))
        EventType.Exam -> {
          if (start == null) emptyList()
          else listOf(r(0, start - EXAM_LEADS[0], "Tomorrow at $time", true), r(1, start - EXAM_LEADS[1], "Starts at $time", true))
        }
        EventType.Appointment -> {
          if (start == null) emptyList()
          else {
            val leave = leaveAlerts && (leaveFromSchedule || (calendar!!.leaveAlerts && calendar.travelMinutes > 0))
            listOfNotNull(
              r(0, eveningAt, "Tomorrow: ${o.title} at $time", true),
              if (leave) null else r(1, start - APPOINTMENT_LEAD, "Starts at $time", true),
            )
          }
        }
        EventType.Class, EventType.Shift, EventType.Event -> emptyList()
      }
    return planned.filter { it.at < it.until }.distinctBy { it.at }.sortedBy { it.at }
  }

  fun planAll(
    occurrences: List<StoredOccurrence>,
    calendars: Map<Long, CalendarInfo>,
    zone: TimeZone,
    threshold: Int,
    leaveAlerts: Boolean = true,
    scheduleLeaves: Set<Long> = emptySet(),
  ): List<CalendarReminder> = occurrences.flatMap { plan(it, calendars[it.calendarId], zone, threshold, leaveAlerts, it.id in scheduleLeaves) }

  /**
   * What to show now: for each event that hasn't started, its latest reminder that's due and not yet [sent]. An
   * earlier one that was missed isn't shown once a later one is due.
   */
  fun due(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): List<CalendarReminder> =
    reminders
      .filter { it.at <= now && it.until > now }
      .groupBy { it.group }
      .mapNotNull { (_, list) -> list.maxByOrNull { it.at } }
      .filter { it.key !in sent }

  /** When the next reminder after [now] is due. */
  fun nextAt(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): Instant? =
    reminders.filter { it.at > now && it.key !in sent }.minOfOrNull { it.at }
}
