package io.github.dl4p1n.waypoint.home

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoWords
import io.github.dl4p1n.waypoint.waiting.Waiting
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/**
 * What Home shows next on the figures strip: the time ("2:00 PM", which the screen splits into "2:00" and "PM"),
 * the words under it ("next: CS 101", "next: Dentist"), and when it is, to compare.
 */
data class NextUp(val at: LocalDateTime, val time: String, val label: String)

/**
 * Home's picks and words on the shared database's rows, for a phone that uses the shared code (the iPhone so far): the
 * Android app's core.home.HomeSummary on kotlinx-datetime, rule for rule (HomeGlanceTest). The phone passes the date
 * and time from its own clock, so Up next and the counts move on at midnight even when nothing in the database changed.
 */
object HomeGlance {
  /** How many rows Up next shows. To do has the rest. */
  const val UP_NEXT_ROWS = 3

  /** How far ahead Up next looks once today and anything overdue are in. */
  const val UP_NEXT_DAYS = 7

  const val LEFT_TODAY = "left today"

  /** Open, not deleted, a top-level row of a kind this phone knows, and not on the shopping list. */
  private fun open(item: ItemEntity): Boolean {
    val kind = item.itemKind
    return !item.done && !item.canceled && item.parentItemId == null && kind != null && kind != ItemKind.Shopping
  }

  /** How many open things are due today, as To do's "left today". */
  fun leftToday(items: List<ItemEntity>, today: LocalDate): Int = items.count { open(it) && it.dueOn == today }

  /** How many open things are from before today. */
  fun overdue(items: List<ItemEntity>, today: LocalDate): Int = items.count { item -> open(item) && item.dueOn.let { it != null && it < today } }

  /** "1 payment to sort out", "3 payments to sort out". */
  fun paymentsLine(count: Int): String = if (count == 1) "1 payment to sort out" else "$count payments to sort out"

  /**
   * The line under the greeting: "2 left today  ·  1 overdue  ·  1 payment to sort out". Overdue and payments only show
   * when there are some.
   */
  fun subLine(leftToday: Int, overdue: Int, payments: Int): String =
    listOfNotNull(
        if (leftToday == 0) "Nothing left today" else "$leftToday $LEFT_TODAY",
        overdue.takeIf { it > 0 }?.let { "$it overdue" },
        payments.takeIf { it > 0 }?.let(::paymentsLine),
      )
      .joinToString("  ·  ")

  /**
   * Up next: anything overdue, then today, then the next week, in To do's order, at most [limit]. Undated items wait on
   * To do. Items waiting on someone that aren't due back yet stay out, as they do on To do.
   */
  fun upNext(items: List<ItemEntity>, today: LocalDate, waits: Map<Long, Waiting> = emptyMap(), limit: Int = UP_NEXT_ROWS): List<ItemEntity> {
    val last = today.plus(UP_NEXT_DAYS, DateTimeUnit.DAY)
    return items
      .filter { item -> open(item) && item.dueOn.let { it != null && it <= last } }
      .filter { item -> waits[item.id]?.isDue(today) ?: true }
      .sortedWith(TodoRows.order)
      .take(limit)
  }

  /** The next open thing today that has a time and hasn't started. Null when nothing else has a time today. */
  fun nextTimed(items: List<ItemEntity>, now: LocalDateTime): ItemEntity? {
    val minute = LocalTime(now.hour, now.minute)
    return items
      .filter { item -> open(item) && item.dueOn == now.date && item.dueAt.let { it != null && it >= minute } }
      .minWithOrNull(compareBy<ItemEntity> { it.dueAt }.thenBy { it.id })
  }

  /** "today", "tomorrow", a weekday for 2 to 6 days ahead, then "Mon, Dec 14", as Android's NextCommitmentWords.day. */
  fun day(date: LocalDate, today: LocalDate): String {
    val days = today.daysUntil(date)
    return when {
      days <= 0 -> "today"
      days == 1 -> "tomorrow"
      days < 7 -> TodoWords.weekday(date)
      else -> TodoWords.day(date)
    }
  }

  /**
   * A calendar commitment's figure: its start time over "next: CS 101", the day when it isn't today, and Leave by when it
   * has leave alerts on and a way to get there (never for a work shift), as Android's NextCommitmentWords.figureLabel.
   */
  fun commitmentNext(c: Commitment, now: LocalDateTime, zone: TimeZone): NextUp {
    val start = c.start.toLocalDateTime(zone)
    val day = if (start.date > now.date) ", ${day(start.date, now.date)}" else ""
    val leaveBy = c.leaveBy?.takeIf { c.type != EventType.Shift }?.toLocalDateTime(zone)
    val leave = leaveBy?.let { "  ·  leave by ${TodoWords.time(it.time)}" }.orEmpty()
    return NextUp(start, TodoWords.time(start.time), "next: ${c.title}$day$leave")
  }

  /** A timed item's figure: its time over "next: Dentist". */
  fun itemNext(item: ItemEntity): NextUp? {
    val date = item.dueOn ?: return null
    val time = item.dueAt ?: return null
    return NextUp(LocalDateTime(date, time), TodoWords.time(time), "next: ${item.title}")
  }

  /**
   * The figures strip's next thing: the calendar's next commitment ([commitment], which hasn't started) or the next timed
   * item today, whichever is sooner. Android shows the commitment whenever there is one; here the sooner one wins, so a
   * dentist at 2 PM isn't hidden behind tomorrow's class. A tie goes to the commitment. Null with neither.
   */
  fun next(commitment: Commitment?, items: List<ItemEntity>, now: LocalDateTime, zone: TimeZone): NextUp? {
    val fromCalendar = commitment?.let { commitmentNext(it, now, zone) }
    val fromItems = nextTimed(items, now)?.let(::itemNext)
    return when {
      fromCalendar == null -> fromItems
      fromItems == null -> fromCalendar
      fromItems.at < fromCalendar.at -> fromItems
      else -> fromCalendar
    }
  }
}
