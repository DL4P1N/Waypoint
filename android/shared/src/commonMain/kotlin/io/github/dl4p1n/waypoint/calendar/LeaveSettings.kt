package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Where Time to leave is set: a calendar, or one entry of the regular schedule. */
enum class LeaveSource { Calendar, Regular }

/** One place's Minutes to get there and Time to leave, as Settings shows them. */
data class LeavePlace(val source: LeaveSource, val id: Long, val name: String, val travelMinutes: Int, val leaveAlerts: Boolean) {
  val key: String get() = "${source.name}-$id"

  /** The box's text: blank for 0, as Android's CalendarOptionsDraft. */
  val travelText: String get() = travelMinutes.takeIf { it > 0 }?.toString().orEmpty()
}

/** What a save said, and whether it was kept. */
data class LeaveReply(val text: String, val ok: Boolean = true)

/**
 * Minutes to get there and Time to leave, for a phone without Android's Schedule settings (the iPhone): each calendar
 * in use, and each entry of the regular schedule that isn't a work shift (a shift never gets Time to leave, since the
 * user works from home). Saving writes the same columns Android's Settings, Schedule writes, so they sync to the PC
 * and Android, with Android's words.
 */
class LeaveSettings(private val db: WaypointDatabase) {
  fun observe(): Flow<List<LeavePlace>> =
    combine(db.calendars().observeActive(), db.regularSchedule().observeActive()) { calendars, entries ->
      calendars.map { LeavePlace(LeaveSource.Calendar, it.id, it.name, it.travelMinutes, it.leaveAlerts) } +
        entries.filter { it.type != EventType.Shift.name }.map { LeavePlace(LeaveSource.Regular, it.id, it.name, it.travelMinutes, it.leaveAlerts) }
    }

  /** Saves [travelText] (blank is 0) and [leaveAlerts] for [place], or says why it can't. */
  suspend fun save(place: LeavePlace, travelText: String, leaveAlerts: Boolean): LeaveReply {
    val travel = CalendarCorrections.travel(travelText) ?: return LeaveReply(CalendarCorrections.TRAVEL_PROBLEM, ok = false)
    when (place.source) {
      LeaveSource.Calendar -> {
        val row = db.calendars().find(place.id) ?: return LeaveReply("", ok = false)
        val changed = row.copy(travelMinutes = travel, leaveAlerts = leaveAlerts)
        if (changed != row) db.calendars().update(changed.copy(changedAt = ""))
      }
      LeaveSource.Regular -> {
        val row = db.regularSchedule().find(place.id) ?: return LeaveReply("", ok = false)
        val changed = row.copy(travelMinutes = travel, leaveAlerts = leaveAlerts)
        if (changed != row) db.regularSchedule().update(changed.copy(changedAt = ""))
      }
    }
    return LeaveReply(CalendarCorrections.saved(place.name))
  }
}
