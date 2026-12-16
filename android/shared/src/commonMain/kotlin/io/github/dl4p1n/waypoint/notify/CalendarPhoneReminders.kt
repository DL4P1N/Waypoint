package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.calendar.CalendarReminder
import io.github.dl4p1n.waypoint.calendar.CalendarReminders
import io.github.dl4p1n.waypoint.calendar.toInfo
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * The calendar's side of the notifications a phone sets ahead: every calendar event's reminder by its type, and the
 * Remind me before set for a series or a title on any device (synced calendar_type_rules rows), from yesterday to two
 * weeks ahead, as the Android app's ScheduleRepository.remindersNow reads them. With [leaveAlerts], the phone sets Time
 * to leave too ([LeavePhoneReminders]), so an appointment whose calendar has it on gets that instead of its 30 minutes
 * before, as on Android; without, it keeps its 30 minutes before.
 */
class CalendarPhoneReminders(
  private val db: WaypointDatabase,
  private val rules: GuessRules,
  private val leaveAlerts: Boolean = false,
  private val zone: () -> TimeZone = TimeZone::currentSystemDefault,
) {
  private val guesser = EventGuesser(rules)

  /** Every reminder in the window, past ones too. */
  suspend fun reminders(now: LocalDateTime): List<CalendarReminder> {
    val today = now.date
    val occurrences =
      db.calendars().occurrencesBetween(today.minus(1, DateTimeUnit.DAY).toString(), today.plus(DAYS_AHEAD, DateTimeUnit.DAY).toString()).map { it.toStored() }
    val calendars = db.calendars().active().associate { it.id to it.toInfo() }
    val chosen = calendars.keys.associateWith { id -> db.typeRules().liveFor(id).filter { it.remindBefore != null }.mapNotNull { it.toRule() } }
    val withChoice = occurrences.map { o ->
      val minutes = chosen[o.calendarId]?.takeIf { it.isNotEmpty() }?.let { CalendarReminders.remindBefore(o.eventUid, o.title, it, guesser::titleStem) }
      if (minutes != null) o.copy(remindBefore = minutes) else o
    }
    return CalendarReminders.planAll(withChoice, calendars, zone(), rules.threshold, leaveAlerts = leaveAlerts)
  }

  /** The notifications for those after [now]. */
  suspend fun planned(now: LocalDateTime): List<PhoneNotification> {
    val zone = zone()
    return CalendarPhoneNotifications.plan(reminders(now), now, zone)
  }

  companion object {
    /** As Android's ScheduleRepository.REMINDER_DAYS_AHEAD. */
    const val DAYS_AHEAD = 15
  }
}
