package io.github.dl4p1n.waypoint.core

import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

/** Moving a row to a new day, and a new time when one was picked. */
object Reschedule {
  /** Only something that doesn't repeat gets a time box: a repeating one keeps its usual time. */
  fun asksForTime(item: Item): Boolean = item.recurrence == null

  /**
   * The item moved to [date] and, when given, [time]. An event keeps its length when its start moves, as on the PC.
   * A repeating item never takes a new time here.
   */
  fun moved(item: Item, date: LocalDate, time: LocalTime?): Item {
    if (time == null || !asksForTime(item)) return item.copy(dueDate = date)
    val end =
      item.endTime?.let { end ->
        val start = item.dueTime ?: return@let end
        time.plus(Duration.between(start, end))
      }
    return item.copy(dueDate = date, dueTime = time, endTime = end)
  }
}
