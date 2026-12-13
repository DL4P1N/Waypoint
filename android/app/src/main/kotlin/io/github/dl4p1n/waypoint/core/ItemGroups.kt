package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * A day's heading on To do and the rows under it, split as on the PC: first what happens at a time (Scheduled), then
 * what's to do. Steps are listed under their parent, not on their own.
 */
data class ItemGroup(val label: String, val scheduled: List<ItemRow>, val todo: List<ItemRow>) {
  /** Every row of the day, scheduled first. */
  val rows: List<ItemRow> get() = scheduled + todo

  /** "Scheduled" shows over the day's scheduled rows whenever there are any. */
  val showsScheduledHeading: Boolean get() = scheduled.isNotEmpty()

  /** "To do" only earns its place when there's a schedule to tell it apart from. */
  val showsTodoHeading: Boolean get() = scheduled.isNotEmpty() && todo.isNotEmpty()
}

/** A row on To do, with its steps indented under it. [steps] is all of them, in the order they were added. */
data class ItemRow(val item: Item, val steps: List<Item> = emptyList()) {
  private val openSteps: List<Item> get() = steps.filter { !it.done }

  /** Only the next open step shows, so a big item stays one small thing. Done ones stay, to be unchecked. */
  val shownSteps: List<Item> get() = steps.filter { it.done } + openSteps.take(1)

  /** "2 more after this", under the next step, or null when it's the last one. */
  val moreSteps: String? get() = (openSteps.size - 1).takeIf { it > 0 }?.let { "$it more after this" }
}

/** How To do is ordered and grouped, ported from the PC's ItemGroups. */
object ItemGroups {
  /** "No date", "Overdue", "Today", "Tomorrow", a weekday name for 2 to 6 days ahead, then "Sun, Nov 8". */
  fun dayLabel(date: LocalDate?, today: LocalDate): String {
    if (date == null) return "No date"
    val days = ChronoUnit.DAYS.between(today, date)
    return when {
      days < 0 -> "Overdue"
      days == 0L -> "Today"
      days == 1L -> "Tomorrow"
      days < 7 -> Formats.weekday(date)
      else -> Formats.day(date)
    }
  }

  /**
   * Dated before undated, then by date, open before done, then by time with timeless ones last, then by id, the
   * order the item was added in.
   */
  val order: Comparator<Item> =
    compareBy<Item> { it.dueDate == null }
      .thenBy { it.dueDate }
      .thenBy { it.done }
      .thenBy { it.dueTime ?: LocalTime.MAX }
      .thenBy { it.dueTime == null }
      .thenBy { it.id }

  /**
   * Whether a done item still shows, crossed out: while its date is today or later, or it was done since yesterday
   * began. Deleted ones never show.
   */
  fun showsWhenDone(item: Item, today: LocalDate): Boolean {
    if (item.canceled || !item.done) return false
    val since = today.minusDays(1).atStartOfDay()
    return (item.dueDate != null && !item.dueDate.isBefore(today)) ||
      (item.doneAt != null && !item.doneAt.isBefore(since))
  }

  /** What To do lists: open items and the done ones that still show, with done ones left out when hidden. */
  fun visible(items: List<Item>, today: LocalDate, hideDone: Boolean): List<Item> =
    items.filter { !it.canceled && (!it.done || (!hideDone && showsWhenDone(it, today))) }

  /** How many done rows Hide done would hide. */
  fun doneCount(items: List<Item>, today: LocalDate): Int = items.count { showsWhenDone(it, today) }

  /** "Hide 2 done", or "Hide done" when there are none. */
  fun hideDoneLabel(count: Int): String = if (count > 0) "Hide $count done" else "Hide done"

  /**
   * Whether something happens at a time rather than being due: a reminder, an exam or an event. These go under the
   * day's "Scheduled" heading, before its to-dos.
   */
  fun isScheduled(item: Item): Boolean = item.kind == ItemKind.Reminder || item.kind == ItemKind.Exam || item.kind == ItemKind.Event

  /** Scheduled rows: open before done, then by when they happen. */
  private val scheduledOrder: Comparator<Item> =
    compareBy<Item> { it.done }.thenBy { it.dueDate == null }.thenBy { it.dueDate }.thenBy { it.dueTime ?: LocalTime.MAX }.thenBy { it.dueTime == null }.thenBy { it.id }

  /** Groups items by day in [order], scheduled ones first in each day, keeping steps with their parent. */
  fun byDay(items: List<Item>, today: LocalDate): List<ItemGroup> {
    val steps = items.filter { it.parentItemId != null }.groupBy { it.parentItemId }
    return items
      .filter { it.parentItemId == null }
      .sortedWith(order)
      .groupBy { dayLabel(it.dueDate, today) }
      .map { (label, list) ->
        val rows = list.map { ItemRow(it, steps[it.id].orEmpty().sortedBy(Item::id)) }
        ItemGroup(label, rows.filter { isScheduled(it.item) }.sortedWith(compareBy(scheduledOrder) { it.item }), rows.filterNot { isScheduled(it.item) })
      }
  }

  /**
   * The line under a row's title, as on the PC: the kind for anything but a task or deadline, then its time (with
   * when it ends), then how often it comes back. "Event  ·  2:00 PM to 3:00 PM". A calendar event says its own type,
   * as Week does: "Appointment", "Work shift".
   */
  fun rowDetail(item: Item): String =
    listOfNotNull(
      item.typeName ?: item.kind.name.takeIf { item.kind != ItemKind.Task && item.kind != ItemKind.Deadline },
      item.dueTime?.let { start -> item.endTime?.let { "${Formats.time(start)} to ${Formats.time(it)}" } ?: Formats.time(start) },
      item.recurrence?.label,
    ).joinToString("  ·  ")

  /**
   * What TalkBack says for a row: its title, what's under it, and Overdue for something open from before today,
   * which the eye gets from the group's heading.
   */
  fun spokenName(item: Item, today: LocalDate): String {
    val overdue = if (!item.done && item.dueDate != null && item.dueDate.isBefore(today)) dayLabel(item.dueDate, today) else null
    return listOfNotNull(item.title, rowDetail(item).replace("  ·  ", ", ").ifEmpty { null }, overdue).joinToString(", ")
  }

  /** When an item is due, using the default time if it has none. */
  fun dueMoment(date: LocalDate, time: LocalTime?): LocalDateTime = date.atTime(time ?: ReminderPlan.DEFAULT_TIME)
}
