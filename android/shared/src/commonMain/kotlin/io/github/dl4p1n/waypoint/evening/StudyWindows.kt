package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.todo.TodoRows
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime

/** A stretch of a day that's taken, travel included, in the phone's local time. */
data class BusyTime(val start: LocalDateTime, val end: LocalDateTime)

/**
 * The briefing's study window, as the PC's StudyWindows: one free stretch today of 30 to 60 minutes for the soonest
 * exam this week, or else the soonest deadline in the next few days. It's worked out fresh each time and nothing is
 * stored. The clock is passed in; shared/evening/summary-vectors.json checks it on both sides.
 */
object StudyWindows {
  const val MIN_MINUTES = 30
  const val MAX_MINUTES = 60
  const val EXAM_DAYS = 7
  const val DEADLINE_DAYS = 3

  /** Windows start on the next five minutes. */
  const val ROUND_MINUTES = 5

  /** Without a wind-down tonight, suggestions stop here. */
  val DEFAULT_DAY_END: LocalTime = LocalTime(22, 0)
  private val DAY_START = LocalTime(8, 0)

  private const val TIMED_ITEM_HOURS = 1L

  /** What's worth studying: [open]'s soonest exam or deadline that isn't past. */
  fun pickTarget(open: List<ItemEntity>, now: LocalDateTime): ItemEntity? {
    val today = now.date
    fun within(item: ItemEntity, days: Int): Boolean {
      val due = item.dueOn ?: return false
      return !due.isBefore(today) && today.daysTo(due) <= days && item.dueAt?.let { due.atTime(it).isAfter(now) } != false
    }
    val live = open.filter { it.parentItemId == null && !it.done }
    val soonest = compareBy<ItemEntity> { it.dueOn }.thenBy(nullsLast()) { it.dueAt }.thenBy { it.id }
    return live.filter { it.itemKind == ItemKind.Exam && within(it, EXAM_DAYS) }.minWithOrNull(soonest)
      ?: live.filter { it.itemKind == ItemKind.Deadline && within(it, DEADLINE_DAYS) }.minWithOrNull(soonest)
  }

  /** When the day's suggestions stop: the start of tonight's wind-down if there is one, else 10 PM. */
  fun dayEnd(now: LocalDateTime, bedtime: BedtimeSchedule): LocalDateTime {
    val fallback = now.date.atTime(DEFAULT_DAY_END)
    val plan = bedtime.plan(now)
    val windDown = bedtime.stages(plan).firstOrNull()?.second
    return if (plan.isSchoolNight && windDown != null && windDown.isBefore(fallback)) windDown else fallback
  }

  /** What's already booked on [day]: [scheduled] (classes and the like, travel included), shifts with the commute, and timed items. */
  fun busy(day: LocalDate, scheduled: List<BusyTime>, shifts: List<WorkShift>, open: List<ItemEntity>): List<BusyTime> {
    val work =
      shifts.filter { it.date == day }.map { shift ->
        // A shift that ends at or before its start runs past midnight.
        val lastDay = if (shift.end > shift.start) day else day.plusDays(1)
        BusyTime(shift.leaveAt, lastDay.atTime(shift.end).plusMinutes(shift.commuteMinutes.toLong()))
      }
    val timed = open.filter { it.dueOn == day && TodoRows.isScheduled(it) }.mapNotNull { item -> item.dueAt?.let { day.atTime(it) } }.map { BusyTime(it, it.plusHours(TIMED_ITEM_HOURS)) }
    return (scheduled + work + timed).sortedBy { it.start }
  }

  /** The first free stretch of at least half an hour from [now] until [dayEnd], capped at an hour. */
  fun firstFree(now: LocalDateTime, dayEnd: LocalDateTime, busy: List<BusyTime>): BusyTime? {
    val dayStart = now.date.atTime(DAY_START)
    var cursor = roundUp(if (now.isAfter(dayStart)) now else dayStart)
    for (taken in busy.sortedBy { it.start } + BusyTime(dayEnd, dayEnd)) {
      val gapEnd = minOf(taken.start, dayEnd)
      if (!cursor.plusMinutes(MIN_MINUTES.toLong()).isAfter(gapEnd)) return BusyTime(cursor, minOf(cursor.plusMinutes(MAX_MINUTES.toLong()), gapEnd))
      if (taken.end.isAfter(cursor)) cursor = roundUp(taken.end)
      if (!cursor.isBefore(dayEnd)) break
    }
    return null
  }

  /** "Study window: 9:00 AM to 10:00 AM for Midterm (Thu)", or null with nothing to study or no room for it. */
  fun line(now: LocalDateTime, open: List<ItemEntity>, busy: List<BusyTime>, dayEnd: LocalDateTime): String? {
    val target = pickTarget(open, now) ?: return null
    val window = firstFree(now, dayEnd, busy) ?: return null
    val day = target.dueOn?.let { " (${EveningClock.shortDayName(it.dayOfWeek)})" } ?: ""
    return "Study window: ${EveningClock.clock(window.start.time)} to ${EveningClock.clock(window.end.time)} for ${target.title}$day"
  }

  /** To the next five minutes, so windows start on a time that reads easily. */
  private fun roundUp(time: LocalDateTime): LocalDateTime {
    val whole = if (time.second > 0 || time.nanosecond > 0) LocalDateTime(time.date, LocalTime(time.hour, time.minute)).plusMinutes(1) else time
    return whole.plusMinutes(((ROUND_MINUTES - whole.minute % ROUND_MINUTES) % ROUND_MINUTES).toLong())
  }
}
