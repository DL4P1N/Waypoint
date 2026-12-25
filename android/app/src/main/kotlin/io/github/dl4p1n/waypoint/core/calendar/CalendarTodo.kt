package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.filters.TodoFilters
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlin.time.toJavaInstant
import kotlinx.datetime.toJavaLocalDate

/**
 * Calendar events as To do rows, as docs/design/general-calendar-plan.md 2.6 says, the same way the PC lists them. Each
 * occurrence of a repeating series is a row of its own by the same rules, so a weekly class never fills To do while a
 * weekly appointment shows the day before and on the day.
 *
 * - Deadline: a row on its day, and it stays until it's done, for [OVERDUE_DAYS], as far back as a calendar read looks.
 * - Exam: a row from 14 days before.
 * - Appointment and Event: today and tomorrow only.
 * - Class and Work shift: never on To do.
 *
 * An all-day event of several days is one row until its last day, under Today while it goes on, as on the PC.
 *
 * A hidden series never shows, and an event the user also typed in shows as the typed item (plan 2.5).
 *
 * A row's id is the occurrence's id made negative, so it can never be taken for a typed item.
 */
object CalendarTodo {
  const val EXAM_DAYS = 14L
  const val OVERDUE_DAYS = 30L

  fun rows(occurrences: List<StoredOccurrence>, today: LocalDate, zone: ZoneId): List<Item> =
    occurrences.filter { !it.hidden && !it.shownAsItem && shows(it, today) }.map { onItsDay(it, toItem(it, zone), today) }

  /** An event of several days is listed on the day it's on: today while it goes on, and its last day once it's over. */
  private fun onItsDay(o: StoredOccurrence, item: Item, today: LocalDate): Item {
    val last = o.lastDay.toJavaLocalDate()
    return if (last > o.date.toJavaLocalDate() && o.date.toJavaLocalDate() < today) item.copy(dueDate = if (last < today) last else today) else item
  }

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
      occurrences(day.minusDays(OVERDUE_DAYS), day.plusDays(EXAM_DAYS + 1)).map { rows(it, day, zone) }
    }

  fun shows(o: StoredOccurrence, today: LocalDate): Boolean {
    val days = ChronoUnit.DAYS.between(today, o.date.toJavaLocalDate())
    val last = o.lastDay.toJavaLocalDate()
    val over = last < today
    return when (o.type) {
      EventType.Deadline -> !over || (!o.done && last >= today.minusDays(OVERDUE_DAYS))
      EventType.Exam -> !over && days <= EXAM_DAYS
      EventType.Appointment, EventType.Event -> !over && days <= 1
      EventType.Class, EventType.Shift -> false
    }
  }

  fun toItem(o: StoredOccurrence, zone: ZoneId): Item {
    val start = o.start?.toJavaInstant()?.atZone(zone)
    val end = o.end?.toJavaInstant()?.atZone(zone)
    val date = if (o.allDay) o.date.toJavaLocalDate() else start!!.toLocalDate()
    return Item(
      id = -o.id,
      kind = when (o.type) {
        EventType.Deadline -> ItemKind.Deadline
        EventType.Exam -> ItemKind.Exam
        else -> ItemKind.Event
      },
      title = o.title,
      dueDate = date,
      dueTime = start?.toLocalTime(),
      endTime = end?.takeIf { start != null && it.isAfter(start) && it.toLocalDate() == date }?.toLocalTime(),
      done = o.done,
      typeName = CalendarCorrections.name(o.type),
      calendarId = o.calendarId,
      course = o.group?.takeIf { it.isNotBlank() }?.let(TodoFilters::shortCourse),
    )
  }

  /** Whether a To do row is a calendar event rather than a typed item. */
  fun isCalendarRow(item: Item) = item.id < 0

  fun occurrenceId(item: Item) = -item.id
}
