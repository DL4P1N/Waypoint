package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.filters.TodoFilters
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/** A calendar event as To do lists it: the day and time it's under, and its type's own name ("Appointment"). */
data class CalendarTodoRow(
  val occurrenceId: Long,
  val kind: ItemKind,
  val title: String,
  val date: LocalDate,
  val time: LocalTime?,
  val endTime: LocalTime?,
  val done: Boolean,
  val typeName: String,
  val calendarId: Long,
  /** The course group's short name ("CS 220"), or null. */
  val course: String?,
  /** The last day it covers. After it a deadline is overdue, and anything else leaves the list. */
  val lastDay: LocalDate,
) {
  /** The row's id: the occurrence's made negative, so it can never be taken for a typed item. */
  val id: Long get() = -occurrenceId

  /** As a row of the shared database's own kind, which the iPhone's pages draw and count. It's never stored. */
  fun toItem() =
    ItemEntity(
      id = id,
      kind = kind.name,
      title = title,
      dueDate = StoredForms.storeDate(date),
      dueTime = StoredForms.storeTime(time),
      endTime = StoredForms.storeTime(endTime),
      done = done,
    )
}

/**
 * Calendar events as To do rows, as docs/design/general-calendar-plan.md 2.6 says, for both phones, the same way the PC
 * lists them. Each occurrence of a repeating series is a row of its own by the same rules, so a weekly class never
 * fills To do while a weekly appointment shows the day before and on the day.
 *
 * - Deadline: a row on its day, and it stays until it's done, for [OVERDUE_DAYS], as far back as a calendar read looks.
 * - Exam: a row from 14 days before.
 * - Appointment and Event: today and tomorrow only.
 * - Class and Work shift: never on To do.
 *
 * An all-day event of several days is one row until its last day, under Today while it goes on, as on the PC.
 *
 * A hidden series never shows, and an event the user also typed in shows as the typed item (plan 2.5).
 */
object CalendarTodo {
  const val EXAM_DAYS = 14
  const val OVERDUE_DAYS = 30

  fun rows(occurrences: List<StoredOccurrence>, today: LocalDate, zone: TimeZone): List<CalendarTodoRow> =
    occurrences.filter { !it.hidden && !it.shownAsItem && shows(it, today) }.map { onItsDay(it, row(it, zone), today) }

  /** An event of several days is listed on the day it's on: today while it goes on, and its last day once it's over. */
  private fun onItsDay(o: StoredOccurrence, row: CalendarTodoRow, today: LocalDate): CalendarTodoRow =
    if (o.lastDay > o.date && o.date < today) row.copy(date = minOf(o.lastDay, today)) else row

  fun shows(o: StoredOccurrence, today: LocalDate): Boolean {
    val days = today.daysUntil(o.date)
    val over = o.lastDay < today
    return when (o.type) {
      EventType.Deadline -> !over || (!o.done && o.lastDay >= today.minus(OVERDUE_DAYS, DateTimeUnit.DAY))
      EventType.Exam -> !over && days <= EXAM_DAYS
      EventType.Appointment, EventType.Event -> !over && days <= 1
      EventType.Class, EventType.Shift -> false
    }
  }

  /** The event on the day it starts, whatever its type. */
  fun row(o: StoredOccurrence, zone: TimeZone): CalendarTodoRow {
    val start = o.start?.toLocalDateTime(zone)
    val end = o.end?.toLocalDateTime(zone)
    val date = if (o.allDay || start == null) o.date else start.date
    return CalendarTodoRow(
      occurrenceId = o.id,
      kind =
        when (o.type) {
          EventType.Deadline -> ItemKind.Deadline
          EventType.Exam -> ItemKind.Exam
          else -> ItemKind.Event
        },
      title = o.title,
      date = date,
      time = start?.time,
      endTime = end?.takeIf { start != null && it > start && it.date == date }?.time,
      done = o.done,
      typeName = CalendarCorrections.name(o.type),
      calendarId = o.calendarId,
      course = o.group?.takeIf { it.isNotBlank() }?.let(TodoFilters::shortCourse),
      lastDay = maxOf(o.lastDay, date),
    )
  }

  /** Whether a To do row with this id is a calendar event rather than a typed item. */
  fun isCalendarRow(id: Long) = id < 0

  fun occurrenceId(id: Long) = -id
}
