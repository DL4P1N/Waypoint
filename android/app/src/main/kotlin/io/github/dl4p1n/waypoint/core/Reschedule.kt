package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.todo.Reschedule
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalTime

/*
 * Moving one of Android's own Item rows to a new day, and a new time when one was picked, by the shared Reschedule
 * rules (todo/RowActions.kt in the shared module), which the iPhone runs too.
 */

/** Only something that doesn't repeat gets a time box: a repeating one keeps its usual time. */
fun Reschedule.asksForTime(item: Item): Boolean = asksForTime(repeats = item.recurrence != null)

/**
 * The item moved to [date] and, when given, [time]. An event keeps its length when its start moves, as on the PC.
 * A repeating item never takes a new time here.
 */
fun Reschedule.moved(item: Item, date: LocalDate, time: LocalTime?): Item {
  if (time == null || !asksForTime(item)) return item.copy(dueDate = date)
  val end = endAfter(item.dueTime?.toKotlinLocalTime(), item.endTime?.toKotlinLocalTime(), time.toKotlinLocalTime())?.toJavaLocalTime()
  return item.copy(dueDate = date, dueTime = time, endTime = end)
}
