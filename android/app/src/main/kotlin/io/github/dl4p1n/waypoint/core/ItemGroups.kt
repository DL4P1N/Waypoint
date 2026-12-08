package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** A day's heading on To do and the rows under it. Steps are listed under their parent, not on their own. */
data class ItemGroup(val label: String, val rows: List<ItemRow>)

/** A row on To do, with its steps indented under it. */
data class ItemRow(val item: Item, val steps: List<Item> = emptyList())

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

  /** Groups items by day in [order], keeping steps with their parent. */
  fun byDay(items: List<Item>, today: LocalDate): List<ItemGroup> {
    val steps = items.filter { it.parentItemId != null }.groupBy { it.parentItemId }
    return items
      .filter { it.parentItemId == null }
      .sortedWith(order)
      .groupBy { dayLabel(it.dueDate, today) }
      .map { (label, list) -> ItemGroup(label, list.map { ItemRow(it, steps[it.id].orEmpty().sortedBy(Item::id)) }) }
  }

  /** The line under a row's title: its time, how often it comes back, and whether it keeps reminding. */
  fun rowDetail(item: Item): String =
    listOfNotNull(
      item.dueTime?.let { start -> item.endTime?.let { "${Formats.time(start)} to ${Formats.time(it)}" } ?: Formats.time(start) },
      item.recurrence?.label,
      item.repeatMinutes?.let { "Keeps reminding until done" },
    ).joinToString("  ·  ")

  /** When an item is due, using the default time if it has none. */
  fun dueMoment(date: LocalDate, time: LocalTime?): LocalDateTime = date.atTime(time ?: ReminderPlan.DEFAULT_TIME)
}
