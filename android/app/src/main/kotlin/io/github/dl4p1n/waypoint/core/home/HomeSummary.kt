package io.github.dl4p1n.waypoint.core.home

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.evening.BedtimePlan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDate

/** One payment app payment that still asks what it was: how much, and who sent it. */
data class PaymentToSort(val cents: Long, val payer: String)

/** The night ahead as Home shows it: the plan, and when its first wind-down stage starts. */
data class NightAhead(val plan: BedtimePlan, val windDownAt: LocalDateTime?)

/**
 * Home's words and picks, kept apart from the screen so they can be tested: the greeting, the line under it, which
 * rows are Up next, and the short lines for money, tonight, shopping, waiting and the latest note. To do keeps every
 * task; Home only gathers a glance of each part of Waypoint.
 */
object HomeSummary {
  const val TITLE = "Home"
  const val UP_NEXT = "Up next"
  const val MONEY = "Money"
  const val TONIGHT = "Tonight"
  const val SHOPPING = "Shopping"
  const val WAITING_ON = "Waiting on"
  const val LATEST_NOTE = "Latest note"
  const val SAFE_TO_SPEND = "Safe to spend today"
  const val NOTHING_UP_NEXT = "Nothing coming up. Enjoy the quiet."
  const val LEFT_TODAY = "left today"
  const val LEFT_THIS_WEEK = "left this week"

  /** How many rows Up next shows. To do has the rest. */
  const val UP_NEXT_ROWS = 3

  /** How far ahead Up next looks once today and anything overdue are in. */
  const val UP_NEXT_DAYS = 7L

  /** "Good morning" from 4 AM, "Good afternoon" from noon, "Good evening" from 5 PM through the small hours. */
  fun greeting(time: LocalTime): String =
    when (time.hour) {
      in 4..11 -> "Good morning"
      in 12..16 -> "Good afternoon"
      else -> "Good evening"
    }

  /** Open, not deleted, a top-level row, and not on the shopping list. Steps show on To do under their parent. */
  private fun open(item: Item): Boolean = !item.done && !item.canceled && item.parentItemId == null && item.kind != ItemKind.Shopping

  /** How many open things are due today, as To do's "left today". */
  fun leftToday(items: List<Item>, today: LocalDate): Int = items.count { open(it) && it.dueDate == today }

  /** How many open things are from before today. */
  fun overdue(items: List<Item>, today: LocalDate): Int = items.count { open(it) && it.dueDate != null && it.dueDate.isBefore(today) }

  /**
   * The line under the greeting: "2 left today  ·  1 overdue  ·  1 payment to sort out". Overdue and payments only
   * show when there are some.
   */
  fun subLine(leftToday: Int, overdue: Int, payments: Int): String =
    listOfNotNull(
      if (leftToday == 0) "Nothing left today" else "$leftToday $LEFT_TODAY",
      overdue.takeIf { it > 0 }?.let { "$it overdue" },
      payments.takeIf { it > 0 }?.let { paymentsLine(it) },
    ).joinToString("  ·  ")

  /**
   * Up next: anything overdue, then today, then the next week, in To do's order, at most [limit]. Items waiting on
   * someone that aren't due back yet stay out, as they do on To do.
   */
  fun upNext(items: List<Item>, today: LocalDate, waits: Map<Long, Waiting> = emptyMap(), limit: Int = UP_NEXT_ROWS): List<Item> {
    val last = today.plusDays(UP_NEXT_DAYS)
    return items
      .filter { open(it) && it.dueDate != null && !it.dueDate.isAfter(last) }
      .filter { item -> waits[item.id]?.isDue(today.toKotlinLocalDate()) ?: true }
      .sortedWith(ItemGroups.order)
      .take(limit)
  }

  /** The words at an Up next row's end: its time today, otherwise its day, "Thu", or "Dec 24" further off. */
  fun rowWhen(item: Item, today: LocalDate): String? {
    val date = item.dueDate ?: return null
    if (date == today) return item.dueTime?.let { Formats.time(it) } ?: "Today"
    val days = ChronoUnit.DAYS.between(today, date)
    return if (days in -6..6) Formats.weekday(date).take(3) else BudgetText.short(date.toKotlinLocalDate())
  }

  /** The line under an Up next row's title: "Deadline", "Event  ·  until 4:00 PM", "Exam  ·  Calculus". */
  fun rowDetail(item: Item): String =
    listOfNotNull(
      item.typeName ?: item.kind.name.takeIf { item.kind != ItemKind.Task },
      item.endTime?.takeIf { item.dueTime != null }?.let { "until ${Formats.time(it)}" },
      item.course,
    ).joinToString("  ·  ")

  /**
   * The next thing today that has a time and hasn't started, for the figures strip's "next" when it's sooner than the
   * calendar's next commitment. Null when nothing else has a time today.
   */
  fun nextTimed(items: List<Item>, now: LocalDateTime): Item? =
    items
      .filter { open(it) && it.dueDate == now.toLocalDate() && it.dueTime != null && !it.dueTime.isBefore(now.toLocalTime().withSecond(0).withNano(0)) }
      .minWithOrNull(compareBy<Item> { it.dueTime }.thenBy { it.id })

  /**
   * Whether the figures strip's "next" is the calendar's next commitment, starting at [commitmentAt], rather than
   * [timed], the next timed thing today: whichever is sooner wins, and a tie goes to the commitment. False with no
   * commitment.
   */
  fun commitmentIsSooner(commitmentAt: LocalDateTime?, timed: Item?): Boolean {
    if (commitmentAt == null) return false
    val timedAt = timed?.dueDate?.let { date -> timed.dueTime?.let(date::atTime) } ?: return true
    return !commitmentAt.isAfter(timedAt)
  }

  /** "1 payment to sort out", "3 payments to sort out". */
  fun paymentsLine(count: Int): String = if (count == 1) "1 payment to sort out" else "$count payments to sort out"

  /** "$25.00 from Jordan", and "and 2 more" when several wait. Null with none. */
  fun paymentsDetail(payments: List<PaymentToSort>): String? {
    val first = payments.firstOrNull() ?: return null
    val more = payments.size - 1
    return "${BudgetText.money(first.cents)} from ${first.payer}" + if (more > 0) " and $more more" else ""
  }

  /** "11:30 PM" with its unit apart, for a figure: ("11:30", "PM"). */
  fun figureTime(time: LocalTime): Pair<String, String?> = Formats.time(time).split(' ', limit = 2).let { it[0] to it.getOrNull(1) }

  /** Under tonight's bedtime: "bedtime  ·  CS 101 at 9:00 AM", or "bedtime  ·  work at 7:00 AM". */
  fun bedtimeLabel(plan: BedtimePlan): String {
    val morning =
      plan.shift?.let { "work at ${Formats.time(it.start.toJavaLocalTime())}" }
        ?: plan.first?.let { "${it.title} at ${Formats.time(it.start.time.toJavaLocalTime())}" }
    return listOfNotNull("bedtime", morning).joinToString("  ·  ")
  }

  /** The night's bedtime for More's Bedtime line, "11:30 PM", only on a night with a morning to get up for. */
  fun bedtimeEnd(night: NightAhead?): String? = night?.plan?.takeIf { it.isSchoolNight }?.let { Formats.time(it.bedtime.time.toJavaLocalTime()) }

  /** Shopping on Home: the first few open things, "Oat milk, Bananas, Coffee filters", or null when it's all bought. */
  fun shoppingLine(shopping: ListOverview?, shown: Int = 3): String? {
    val open = shopping?.entries?.filter { !it.done }.orEmpty()
    if (open.isEmpty()) return null
    val names = open.take(shown).joinToString(", ") { it.text }
    return if (open.size > shown) "$names, and ${open.size - shown} more" else names
  }

  /** "3 left". */
  fun leftCount(count: Int): String = "$count left"

  /** The wait to show on Home: the one due back first, or the one that's been waiting longest when none is due. */
  fun firstWait(waits: Collection<Waiting>): Waiting? = waits.minWithOrNull(compareBy<Waiting> { it.followUpOn }.thenBy { it.since })

  /** How long a wait has gone on: "Today", "1 day", "4 days". */
  fun waitedFor(waiting: Waiting, today: LocalDate): String =
    when (val days = ChronoUnit.DAYS.between(waiting.since.date.toJavaLocalDate(), today).coerceAtLeast(0)) {
      0L -> "Today"
      1L -> "1 day"
      else -> "$days days"
    }

  /** More's count for Lists: "8 left", or nothing when every list is done. */
  fun listsLeft(lists: List<ListOverview>): String? = lists.sumOf { it.openCount }.takeIf { it > 0 }?.let(::leftCount)
}
