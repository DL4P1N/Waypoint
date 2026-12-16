package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.find.FoundPage
import io.github.dl4p1n.waypoint.find.FoundTarget
import io.github.dl4p1n.waypoint.find.FoundThing
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Where a purchase is on the Budget page: the month it counts in and the category it's under there. */
data class PurchasePlace(val month: LocalDate, val category: String)

/**
 * The budget as Home glances at it: safe to spend today while there's some left, why it says what it does, and the
 * payments from the payment app that still ask what they were.
 */
data class BudgetGlance(val safeToSpend: Long?, val safeReason: String?, val payments: List<PaymentAppRepayment>)

/**
 * The budget as other pages show it: To do's money line, and purchases in Find anywhere, worded as the PC's
 * TodayView.SafeToSpendLine and FindView.
 */
object BudgetLinks {
  /**
   * To do's money line, or null with no monthly budget or nothing left today. A $0.00 isn't a thing to do, so it
   * stays on Budget, which explains it.
   */
  fun safeToSpendLine(data: BudgetData, today: LocalDate, zone: TimeZone = TimeZone.currentSystemDefault()): String? {
    val book = BudgetBook(data, zone, null)
    val cents = book.safeToSpend(today)?.takeIf { it > 0 } ?: return null
    val reason = book.safeToSpendReason(today)?.let { ". $it" } ?: ""
    return "Safe to spend today: ${BudgetText.money(cents)}$reason"
  }

  /** Home's glance at the budget, read once from [data] as it is [today]. */
  fun glance(data: BudgetData, today: LocalDate, zone: TimeZone = TimeZone.currentSystemDefault()): BudgetGlance {
    val book = BudgetBook(data, zone, null)
    return BudgetGlance(book.safeToSpend(today)?.takeIf { it > 0 }, book.safeToSpendReason(today), book.waitingRepayments())
  }

  /**
   * To do's "left this week" figure: what's left this week across the weekly categories, as Budget's Overview says it,
   * or null when no category is weekly, so there's no week to count.
   */
  fun leftThisWeek(data: BudgetData, today: LocalDate, zone: TimeZone = TimeZone.currentSystemDefault()): Long? {
    val details = BudgetBook(data, zone, null).categoryDetails(today.withDayOfMonth(1), today)
    if (details.none { it.weekCapCents != null }) return null
    return BudgetReport.leftThisWeek(details)
  }

  /** Find anywhere's purchases: every word typed in the merchant or category, newest first. */
  fun find(data: BudgetData, words: String, today: LocalDate, limit: Int, zone: TimeZone = TimeZone.currentSystemDefault()): List<FoundThing> =
    PurchaseSearch.search(data, words, today, limit, zone).map(::found)

  /** A purchase as Find lists it: the merchant's clean name, then "Dec 8, $12.50" (the PC's "Budget, Dec 8, $12.50"). */
  fun found(row: SpendingRow): FoundThing =
    FoundThing(FoundPage.Budget, MerchantName.clean(row.title), "${BudgetText.short(row.date)}, ${BudgetText.money(row.amountCents)}", FoundTarget.Purchase(row.id))

  /** The month and category a counted purchase shows under, or null if it isn't on the budget. */
  fun place(data: BudgetData, purchaseId: Long, zone: TimeZone = TimeZone.currentSystemDefault()): PurchasePlace? =
    BudgetBook(data, zone, null).spending(EARLIEST_DAY, LATEST_DAY).firstOrNull { it.id == purchaseId }?.let { PurchasePlace(it.date.withDayOfMonth(1), it.category) }
}
