package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.time.Duration.Companion.days
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

/** A timed shift read from a work calendar, in local time, with the calendar's name. */
data class WorkCalendarShift(val calendar: String, val start: LocalDateTime, val end: LocalDateTime)

/**
 * The shifts pay is estimated from, by the PC's rules (PayShifts.cs): the hours typed under Work hours, and the shifts
 * in the calendars set to Usually Work shift, each counted once. Both are held to shared/budget/pay-shift-vectors.json.
 *
 * A date with its own typed hours, a day off included, is just those. Otherwise the calendar's shifts that day are
 * what's worked, in place of the usual hours. On a day the calendar has none the usual hours count, unless the
 * calendar has them on that weekday in the weeks around it ([Commitments]), so a shift it dropped or moved isn't paid
 * at its old time. Time two shifts share counts once.
 */
object PayShifts {
  /** Both sides are called this when they're compared: typed hours have no name, and any shift will do. */
  private const val ANY_SHIFT = "Work"

  private val NO_CODES = Regex("(?!)")

  private data class Stretch(val start: LocalDateTime, val end: LocalDateTime, val calendar: String?)

  /** [typed] gives a day's typed shifts, and whether they were typed for that date alone. */
  fun join(calendar: List<WorkCalendarShift>, typed: (LocalDate) -> Pair<List<WorkShift>, Boolean>): (LocalDate) -> List<WorkShift> {
    // One with no end says nothing about its hours, and one of a day or more isn't a shift.
    val byDay = calendar.filter { it.end > it.start && wall(it.end) - wall(it.start) < 1.days }.groupBy { it.start.date }
    if (byDay.isEmpty()) return { typed(it).first }
    val slots = byDay.values.flatten().mapIndexed { index, shift ->
      Commitment(wall(shift.start), wall(shift.end), ANY_SHIFT, EventType.Shift, CommitmentSource.Calendar, "$index")
    }

    /** Whether the usual hours count on a day the calendar has no shift. */
    fun stays(shift: WorkShift): Boolean {
      val entry = ScheduleEntry("usual", ANY_SHIFT, EventType.Shift, setOf(shift.date.dayOfWeek), shift.start, shift.end)
      return Commitments(listOf(entry), slots, TimeZone.UTC, NO_CODES).on(shift.date).isNotEmpty()
    }

    fun on(date: LocalDate): List<Stretch> {
      val (shifts, dated) = typed(date)
      if (!dated) byDay[date]?.let { found -> return found.map { Stretch(it.start, it.end, it.calendar) } }
      return shifts.filter { it.end != it.start && (dated || stays(it)) }
        .map { Stretch(date.atTime(it.start), (if (it.end > it.start) date else date.plusDays(1)).atTime(it.end), null) }
    }

    return { date ->
      // The day before too, since a night shift ends in this one.
      var until = on(date.minusDays(1)).maxOfOrNull { it.end }
      val counted = mutableListOf<WorkShift>()
      for (shift in on(date).sortedBy { it.start }) {
        val start = until?.let { maxOf(it, shift.start) } ?: shift.start
        if (shift.end > start) {
          counted += WorkShift(date, start.time, shift.end.time, shift.calendar)
          until = shift.end
        }
      }
      counted
    }
  }

  /** A wall time as an instant, to compare and measure hours as the clock shows them, as typed hours are. */
  private fun wall(time: LocalDateTime) = time.toInstant(TimeZone.UTC)
}
