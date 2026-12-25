package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The open items the morning briefing, its study window and the Sunday summary read, as the PC's GetOpenItems: the
 * typed ones and the calendar events To do lists, in due order. Without the events a dentist's appointment that only
 * a calendar has would be missing from "Scheduled today" on the phone and there on the PC.
 */
object BriefingItems {
  /** An exam from a calendar is listed from this many days before, as the PC's ExamShowsDaysAhead. */
  const val EXAM_DAYS = 14

  /** [typed] and the events of [occurrences] that are on To do on [today], by day, then by time with timeless ones last. */
  fun open(typed: List<ItemEntity>, occurrences: List<StoredOccurrence>, today: LocalDate, zone: TimeZone): List<ItemEntity> =
    (typed + fromCalendar(occurrences, today, zone)).sortedWith(order)

  /**
   * The calendar events that are on To do on [today], as items: a deadline until its day is over, an exam from
   * [EXAM_DAYS] days before, an appointment or event today and tomorrow, and never a class or a shift. One that is
   * hidden, checked off, over, or shown as the typed item it matched is left out. An all-day event of several days is
   * on today while it goes on. An item's id is the occurrence's made negative, so it's never taken for a typed one.
   */
  fun fromCalendar(occurrences: List<StoredOccurrence>, today: LocalDate, zone: TimeZone): List<ItemEntity> =
    occurrences
      .filter { !it.hidden && !it.shownAsItem && !it.done && it.lastDay >= today && listed(it, today) }
      .sortedBy { it.id }
      .map { o ->
        val start = o.start?.toLocalDateTime(zone)
        val day = if (o.allDay || start == null) o.date else start.date
        ItemEntity(
          id = -o.id,
          kind = kind(o.type).name,
          title = o.title,
          dueDate = StoredForms.storeDate(if (o.lastDay > day && day < today) today else day),
          dueTime = StoredForms.storeTime(start?.time),
        )
      }

  private fun listed(o: StoredOccurrence, today: LocalDate): Boolean =
    when (o.type) {
      EventType.Deadline -> true
      EventType.Exam -> today.daysTo(o.date) <= EXAM_DAYS
      EventType.Appointment, EventType.Event -> today.daysTo(o.date) <= 1
      EventType.Class, EventType.Shift -> false
    }

  private fun kind(type: EventType): ItemKind =
    when (type) {
      EventType.Deadline -> ItemKind.Deadline
      EventType.Exam -> ItemKind.Exam
      else -> ItemKind.Event
    }

  private val order: Comparator<ItemEntity> = compareBy<ItemEntity> { it.dueOn == null }.thenBy { it.dueOn }.thenBy { it.dueAt == null }.thenBy { it.dueAt }
}
