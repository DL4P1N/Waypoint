package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.LocalDate

/** Which comes first in a date of numbers, such as 01/03/2026. */
enum class DateOrder { MonthFirst, DayFirst }

/**
 * What's known about an account's dates before its file is read, for a file that doesn't show the order itself, as the
 * PC's DateOrderKnown (shared/budget/import-vectors.json). [remembered] is what an earlier file of the account showed,
 * or the person said about one, [monthFirstRegion] whether the phone's region writes the month first (passed in, never
 * read here), and [answer] what the person said about this file.
 */
data class DateOrderKnown(val remembered: DateOrder? = null, val monthFirstRegion: Boolean = true, val answer: DateOrder? = null) {
  /** What to remember for the account, once the file was read: what it showed itself, or the answer given for it. */
  var settled: DateOrder? = null
    internal set
}

/**
 * A file whose dates read both ways, with nothing to settle it. [example] is one of them, as written, and the day it is
 * each way. Nothing of the file is kept until the person says.
 */
class DateOrderUnclear(val example: String, val dayFirst: LocalDate, val monthFirst: LocalDate) :
  StatementProblem("I can't tell whether the dates in that file put the day or the month first. Import it on Budget on the PC, which asks.") {
  /** The account whose files the answer is kept for. */
  var account: String = ""
    internal set

  /** The example both ways, and what the answer is kept for. */
  fun describe(): String = "$example could be ${BudgetText.short(dayFirst)} or ${BudgetText.short(monthFirst)}. The answer is remembered for $account files."

  fun label(order: DateOrder): String =
    if (order == DateOrder.DayFirst) "The day (${BudgetText.short(dayFirst)})" else "The month (${BudgetText.short(monthFirst)})"

  companion object {
    const val QUESTION = "Which comes first in this file's dates, the day or the month?"

    /** Said for a file left out because the question was closed. */
    const val NOT_PICKED = "No order was picked for its dates."
  }
}

/** Where each account's order is remembered, and how a region's own is told (the PC's DateOrders). */
object DateOrders {
  // One synced preference for each account a bank file can be for (sync/schema.json), so an answer for one never takes
  // the place of another's, and the same file reads the same on every device.
  const val CHECKING_KEY = "date_order_checking"
  const val CARD_KEY = "date_order_card"
  const val REWARDS_CARD_KEY = "date_order_rewards_card"
  const val PAYMENT_APP_KEY = "date_order_payment_app"

  /** What every one of them starts with. */
  const val PREFIX = "date_order_"

  private const val DAY = "day"
  private const val MONTH = "month"

  /** What's kept, or null when nothing is or it can't be read. */
  fun read(kept: String?): DateOrder? = when (kept) {
    DAY -> DateOrder.DayFirst
    MONTH -> DateOrder.MonthFirst
    else -> null
  }

  fun write(order: DateOrder): String = if (order == DateOrder.DayFirst) DAY else MONTH

  /**
   * Whether a region's short date pattern, such as M/d/y, starts with the month. One that starts with the year says
   * nothing about how that region's banks write a date without the year in front.
   */
  fun startsWithMonth(pattern: String): Boolean = pattern.firstOrNull { it in "dMLy" }.let { it == 'M' || it == 'L' }
}
