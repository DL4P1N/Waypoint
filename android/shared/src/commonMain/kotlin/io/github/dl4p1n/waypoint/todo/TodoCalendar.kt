package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.CorrectionReply
import io.github.dl4p1n.waypoint.calendar.EventMatches
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * What To do has from the calendars, for a phone that uses the shared [TodoModel]: the events as rows ([CalendarTodo]),
 * and what a row's menu does, through the same [WeekStore], [SeriesCorrections] and [EventMatches] the Week page uses.
 * To do, Home, Up next's widget and Find all take their events from here, so each shows the same ones.
 */
class TodoCalendar(private val week: WeekStore, private val corrections: SeriesCorrections, private val matches: EventMatches, private val zone: () -> TimeZone) {
  /** The events on To do on [day], worked out again whenever one changes. */
  fun rows(day: LocalDate): Flow<List<CalendarTodoRow>> =
    week.observeOccurrences(day.minus(CalendarTodo.OVERDUE_DAYS, DateTimeUnit.DAY), day.plus(CalendarTodo.EXAM_DAYS + 1, DateTimeUnit.DAY)).map { CalendarTodo.rows(it, day, zone()) }

  suspend fun rowsNow(day: LocalDate): List<CalendarTodoRow> = rows(day).first()

  /** Typed items that show for an event too, whose menu has Not the same. */
  val matchedItems: Flow<Set<Long>> get() = matches.observeMatchedItems()

  suspend fun setDone(occurrenceId: Long, done: Boolean) = week.setDone(occurrenceId, done)

  suspend fun correct(occurrenceId: Long, type: EventType?): CorrectionReply? = corrections.correct(occurrenceId, type)

  suspend fun remindBefore(occurrenceId: Long, minutes: Int?): CorrectionReply? = corrections.remindBefore(occurrenceId, minutes)

  suspend fun seriesRemindBefore(occurrenceId: Long): Int? = corrections.seriesRemindBefore(occurrenceId)

  /** Not the same, or null when they weren't matched. It's for good, so there's no Undo. */
  suspend fun notTheSame(itemId: Long, title: String): CorrectionReply? = if (matches.notTheSame(itemId)) CorrectionReply(CalendarCorrections.notTheSame(title)) else null
}
