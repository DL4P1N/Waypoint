package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.Formats
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.time.toJavaInstant
import kotlinx.datetime.toJavaLocalDate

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
 *   Time to leave on and minutes to get there (the leave alerts do that), else 30 minutes before. With Got it.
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
  val EVENING_BEFORE: LocalTime = LocalTime.of(19, 0)
  val EXAM_LEADS: List<Duration> = listOf(Duration.ofDays(1), Duration.ofMinutes(45))
  val APPOINTMENT_LEAD: Duration = Duration.ofMinutes(30)

  /**
   * The number in a Remind me before reminder's key, apart from the type's own. The choice follows it ("9-60"), so a
   * new choice rings after an earlier one has. Keys kept by versions before that end in the number alone.
   */
  private const val CHOSEN = 9

  /** In what was sent, after an event's [CHOSEN]: a Remind me before rang by this moment, so one set for no later than it doesn't. */
  private const val BY = " by "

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
   * Every reminder of one occurrence, past ones too, soonest first. Each is before the event starts.
   * [leaveFromSchedule] says it stands in for a regular schedule entry that has Time to leave (the shared
   * TimeToLeave.scheduleLeaves): that is its alert for getting there, so an appointment keeps only the evening before.
   */
  fun plan(o: StoredOccurrence, calendar: CalendarInfo?, zone: ZoneId, threshold: Int, leaveFromSchedule: Boolean = false): List<CalendarReminder> {
    if (!reminds(o, calendar, threshold)) return emptyList()
    val start = o.start?.toJavaInstant()?.atZone(zone)
    val date = o.date.toJavaLocalDate()
    val due = start ?: date.atStartOfDay(zone)
    val eveningAt = date.minusDays(1).atTime(EVENING_BEFORE).atZone(zone).toInstant()
    val time = start?.let { Formats.time(it.toLocalTime()) }
    val ref = "${StoredOccurrence.REF_PREFIX}${o.id}@${due.toInstant()}"
    fun r(n: Any, at: Instant, text: String, gotIt: Boolean) = CalendarReminder(o.id, "$ref/$n", at, due.toInstant(), o.title, text, gotIt)
    val chosen = o.remindBefore
    val planned =
      if (chosen != null) {
        val evening = chosen == CalendarCorrections.EVENING_BEFORE || start == null
        val at = if (evening) eveningAt else start!!.minusMinutes(chosen.toLong()).toInstant()
        val text =
          when {
            o.type == EventType.Deadline -> if (evening) (if (time != null) "Due tomorrow at $time" else "Due tomorrow") else "Due at $time"
            evening -> if (time != null) "Tomorrow at $time" else "Tomorrow"
            else -> "Starts at $time"
          }
        listOf(r("$CHOSEN-${if (evening) "evening" else chosen}", at, text, true))
      } else when (o.type) {
        EventType.Deadline -> listOf(r(0, eveningAt, if (time != null) "Due tomorrow at $time" else "Due tomorrow", false))
        EventType.Exam -> {
          if (start == null) emptyList()
          else listOf(r(0, start.minus(EXAM_LEADS[0]).toInstant(), "Tomorrow at $time", true), r(1, start.minus(EXAM_LEADS[1]).toInstant(), "Starts at $time", true))
        }
        EventType.Appointment -> {
          if (start == null) emptyList()
          else {
            val leave = leaveFromSchedule || (calendar!!.leaveAlerts && calendar.travelMinutes > 0)
            listOfNotNull(
              r(0, eveningAt, "Tomorrow: ${o.title} at $time", true),
              if (leave) null else r(1, start.minus(APPOINTMENT_LEAD).toInstant(), "Starts at $time", true),
            )
          }
        }
        EventType.Class, EventType.Shift, EventType.Event -> emptyList()
      }
    return planned.filter { it.at.isBefore(it.until) }.distinctBy { it.at }.sortedBy { it.at }
  }

  fun planAll(occurrences: List<StoredOccurrence>, calendars: Map<Long, CalendarInfo>, zone: ZoneId, threshold: Int, scheduleLeaves: Set<Long> = emptySet()): List<CalendarReminder> =
    occurrences.flatMap { plan(it, calendars[it.calendarId], zone, threshold, it.id in scheduleLeaves) }

  /**
   * What to show now: for each event that hasn't started, its latest reminder that's due and not yet [sent]. An
   * earlier one that was missed isn't shown once a later one is due.
   */
  fun due(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): List<CalendarReminder> =
    reminders
      .filter { !it.at.isAfter(now) && it.until.isAfter(now) }
      .groupBy { it.group }
      .mapNotNull { (_, list) -> list.maxByOrNull { it.at } }
      .filter { it.key !in sent && !passed(it, sent) }

  private fun isChosen(r: CalendarReminder) = r.key.startsWith("${r.group}/$CHOSEN-")

  /** A choice whose time had come by the time another choice rang for its event: there's nothing left for it to say. */
  private fun passed(r: CalendarReminder, sent: Set<String>): Boolean {
    val mark = "${r.group}/$CHOSEN$BY"
    return isChosen(r) && sent.any { it.startsWith(mark) && !r.at.isAfter(Instant.parse(it.removePrefix(mark))) }
  }

  /** What was sent, with [shown] at [now] added. */
  fun withShown(sent: Set<String>, shown: List<CalendarReminder>, now: Instant): Set<String> =
    sent + shown.map { it.key } + shown.filter(::isChosen).map { "${it.group}/$CHOSEN$BY$now" }

  /**
   * What an earlier version kept as sent. Its key for a Remind me before didn't say which choice rang, only that one
   * had by [now], so any choice set for before then counts as rung and a later one still rings.
   */
  fun upgraded(sent: Set<String>, now: Instant): Set<String> = sent.map { if (it.endsWith("/$CHOSEN")) "$it$BY$now" else it }.toSet()

  /** When the next reminder after [now] is due, for the alarm. */
  fun nextAt(reminders: List<CalendarReminder>, now: Instant, sent: Set<String>): Instant? =
    reminders.filter { it.at.isAfter(now) && it.key !in sent }.minOfOrNull { it.at }
}
