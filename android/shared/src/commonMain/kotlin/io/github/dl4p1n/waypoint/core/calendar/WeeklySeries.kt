package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.daysTo
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Spots events that come back every week without saying so: a work rota or a school feed often sends each week's
 * meeting as its own event. That's the guesser's `seenWeekly` (docs/design/general-calendar-plan.md 3.1: "the same series
 * appears weekly 3 or more times").
 *
 * Events with an RRULE are left to their rule. The rest are grouped by title stem, weekday and start time in the
 * user's zone, and a group counts as weekly when it has [MIN_WEEKS] dates in a row, each a week after the last.
 */
object WeeklySeries {
  const val MIN_WEEKS = 3

  /** The UIDs of the events that are seen weekly. [stem] is the guesser's title stem. */
  fun seenWeekly(occurrences: List<CalendarOccurrence>, zone: TimeZone, stem: (String) -> String): Set<String> {
    val groups = occurrences
      .filter { !it.allDay && it.start != null && it.rrule.isNullOrBlank() }
      .groupBy {
        val local = it.start!!.toLocalDateTime(zone)
        Triple(stem(it.summary), local.dayOfWeek, local.time)
      }
    val weekly = mutableSetOf<String>()
    for (group in groups.values) {
      val dates = group.map { it.start!!.toLocalDateTime(zone).date }.distinct().sorted()
      var run = 1
      for (index in 1 until dates.size) {
        run = if (dates[index - 1].daysTo(dates[index]) == 7L) run + 1 else 1
        if (run >= MIN_WEEKS) {
          group.mapTo(weekly) { it.uid }
          break
        }
      }
    }
    return weekly
  }
}
