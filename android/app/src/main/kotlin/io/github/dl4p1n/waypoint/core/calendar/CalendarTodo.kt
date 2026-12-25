package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.CalendarTodo as SharedTodo
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.Item
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinTimeZone

/**
 * The shared [SharedTodo]'s rows (docs/design/general-calendar-plan.md 2.6) as this app's items, on java.time. A row's id is
 * the occurrence's id made negative, so it can never be taken for a typed item.
 */
object CalendarTodo {
  fun rows(occurrences: List<StoredOccurrence>, today: LocalDate, zone: ZoneId): List<Item> =
    SharedTodo.rows(occurrences, today.toKotlinLocalDate(), zone.toKotlinTimeZone()).map(::item)

  /** Today's date, checked every half minute, sent again only when the day turns. */
  fun days(now: () -> LocalDateTime): Flow<LocalDate> =
    flow {
        while (true) {
          emit(now().toLocalDate())
          delay(30_000)
        }
      }
      .distinctUntilChanged()

  /**
   * To do's calendar rows, following [days]: each new day reads its own window of [occurrences] and judges the rows
   * against that day, so the rows turn over at midnight and not only at the next database write.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun rowsByDay(days: Flow<LocalDate>, occurrences: (LocalDate, LocalDate) -> Flow<List<StoredOccurrence>>, zone: ZoneId): Flow<List<Item>> =
    days.distinctUntilChanged().flatMapLatest { day ->
      occurrences(day.minusDays(SharedTodo.OVERDUE_DAYS.toLong()), day.plusDays(SharedTodo.EXAM_DAYS + 1L)).map { rows(it, day, zone) }
    }

  /** The event on the day it starts, whatever its type. */
  fun toItem(o: StoredOccurrence, zone: ZoneId): Item = item(SharedTodo.row(o, zone.toKotlinTimeZone()))

  private fun item(row: CalendarTodoRow) =
    Item(
      id = row.id,
      kind = row.kind,
      title = row.title,
      dueDate = row.date.toJavaLocalDate(),
      dueTime = row.time?.toJavaLocalTime(),
      endTime = row.endTime?.toJavaLocalTime(),
      done = row.done,
      typeName = row.typeName,
      calendarId = row.calendarId,
      course = row.course,
    )

  /** Whether a To do row is a calendar event rather than a typed item. */
  fun isCalendarRow(item: Item) = SharedTodo.isCalendarRow(item.id)

  fun occurrenceId(item: Item) = SharedTodo.occurrenceId(item.id)
}
