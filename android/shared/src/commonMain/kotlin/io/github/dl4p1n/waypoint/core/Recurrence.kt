package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.time.atDay
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMonths
import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth

enum class RecurrenceUnit { Day, Week, Month }

/**
 * How often an item comes back. DayOfMonth keeps "the 31st" from drifting after a short month. Stored as the PC
 * stores it: "Unit/Interval/DayOfMonth", such as "Month/1/31" or "Week/2/". Shared by both phones; the Android app
 * reaches [next] and [startingOn] with java.time through RecurrenceDates.
 */
data class Recurrence(val unit: RecurrenceUnit, val interval: Int = 1, val dayOfMonth: Int? = null) {
  /** "Every day", "Every 2 weeks". */
  val label: String
    get() {
      val unit = unit.name.lowercase()
      return if (interval > 1) "Every $interval ${unit}s" else "Every $unit"
    }

  fun format(): String = "${unit.name}/$interval/${dayOfMonth ?: ""}"

  /** The first occurrence after [after], stepping on from [from], so missed ones don't pile up. */
  fun next(from: LocalDate, after: LocalDate): LocalDate {
    var next = from
    do {
      next = step(next)
    } while (!next.isAfter(after))
    return next
  }

  /**
   * Whether [day] is one of the days this comes on, counted from [on], a day it does come on. Every other day from a
   * Wednesday falls on the Monday before, and not on the Tuesday.
   */
  fun falls(on: LocalDate, day: LocalDate): Boolean {
    val every = interval.coerceAtLeast(1)
    if (unit != RecurrenceUnit.Month) return day.daysTo(on) % (if (unit == RecurrenceUnit.Week) every * 7L else every.toLong()) == 0L
    val months = (on.year - day.year) * 12 + on.month.ordinal - day.month.ordinal
    return months % every == 0 && day.day == minOf(dayOfMonth ?: on.day, day.lengthOfMonth())
  }

  private fun step(date: LocalDate): LocalDate {
    val every = interval.coerceAtLeast(1)
    if (unit != RecurrenceUnit.Month) {
      return date.plusDays(if (unit == RecurrenceUnit.Week) every * 7L else every.toLong())
    }

    val month = date.yearMonth.plusMonths(every.toLong())
    return month.atDay(minOf(dayOfMonth ?: date.day, month.lengthOfMonth()))
  }

  companion object {
    fun parse(text: String?): Recurrence? {
      if (text.isNullOrBlank()) return null
      val parts = text.split('/')
      return Recurrence(
        RecurrenceUnit.valueOf(parts[0]),
        parts[1].toInt(),
        parts.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toInt(),
      )
    }

    /** A repeat with its interval kept to at least one, and its day of the month taken from the first date. */
    fun startingOn(unit: RecurrenceUnit, interval: Int, first: LocalDate): Recurrence =
      Recurrence(unit, interval.coerceAtLeast(1), if (unit == RecurrenceUnit.Month) first.day else null)
  }
}
