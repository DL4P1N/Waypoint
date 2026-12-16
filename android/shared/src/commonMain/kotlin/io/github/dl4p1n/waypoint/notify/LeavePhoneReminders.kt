package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.calendar.TimeToLeave
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.evening.StoredEveningCalendar
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/**
 * Time to leave's side of the notifications a phone sets ahead: the regular schedule's and the calendars' classes,
 * exams and appointments with Time to leave on and minutes to get there (set in Settings or synced from the PC and
 * Android), from today to [DAYS_AHEAD] days on, as [LeavePhoneNotifications]. Android checks today and tomorrow each
 * time it wakes; a phone that sets them ahead looks further, and the 64's cut keeps the soonest. Work shifts never get
 * one, since the user works from home.
 */
class LeavePhoneReminders(db: WaypointDatabase, private val zone: () -> TimeZone = TimeZone::currentSystemDefault) {
  private val calendar = StoredEveningCalendar(db)

  /** The notifications after [now]. */
  suspend fun planned(now: LocalDateTime): List<PhoneNotification> {
    val zone = zone()
    val today = now.date
    val commitments = calendar.commitments(today, today.plus(DAYS_AHEAD - 1, DateTimeUnit.DAY), zone)
    return LeavePhoneNotifications.plan(TimeToLeave.ahead(commitments, today, DAYS_AHEAD), now, zone, busy = commitments::isBusy)
  }

  companion object {
    /** Today and the week after it. */
    const val DAYS_AHEAD = 8
  }
}
