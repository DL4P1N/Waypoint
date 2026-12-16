package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * A made-up class with a way to get there, for a test launch's screenshot of Home's "leave by" (the iPhone's
 * -waypointLeaveDemo): on the regular schedule, starting at the first quarter hour at least an hour after [now], with
 * 20 minutes to get there and Time to leave on, so both of its alerts are still ahead. Nothing here is real.
 */
object LeaveDemo {
  const val TITLE = "Made-up CS 101"
  const val PLACE = "Room 100"
  const val TRAVEL_MINUTES = 20
  const val LENGTH_MINUTES = 50

  /** The first quarter hour at least an hour after [now]. */
  fun start(now: LocalDateTime): LocalDateTime {
    val later = now.plusMinutes(60)
    val past = later.minute % 15
    val rounded = LocalDateTime(later.date, LocalTime(later.hour, later.minute - past))
    return if (past == 0 && later.second == 0 && later.nanosecond == 0) rounded else rounded.plusMinutes(15)
  }

  suspend fun putIn(db: WaypointDatabase, now: LocalDateTime) {
    val start = start(now)
    val end = start.plusMinutes(LENGTH_MINUTES.toLong())
    val day = start.date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
    db.regularSchedule().insert(
      RegularEntryEntity(
        name = TITLE,
        type = "Class",
        place = PLACE,
        days = day,
        startTime = StoredForms.storeTime(start.time)!!,
        endTime = StoredForms.storeTime(end.time)!!,
        travelMinutes = TRAVEL_MINUTES,
        leaveAlerts = true,
        // Only on its day, so it's the next thing on Home and only one week's alerts are set.
        startsOn = start.date.toString(),
        endsOn = start.date.toString(),
        addedAt = StoredForms.storeMoment(now)!!,
      )
    )
  }
}
