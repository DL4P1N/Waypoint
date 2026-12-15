package io.github.dl4p1n.waypoint.core.budget

import io.github.dl4p1n.waypoint.core.find.FoundPage
import io.github.dl4p1n.waypoint.core.find.FoundTarget
import io.github.dl4p1n.waypoint.core.find.FoundThing
import java.time.LocalDate
import java.time.ZoneId

/** Where a purchase is on the Budget page: the month it counts in and the category it's under there. */
data class PurchasePlace(val month: LocalDate, val category: String)

/**
 * The budget as other pages show it: To do's money line, and purchases in Find anywhere, worded as the PC's
 * TodayView.SafeToSpendLine and FindView.
 */
object BudgetLinks {
  /**
   * To do's money line, or null with no monthly budget or nothing left today. A $0.00 isn't a thing to do, so it
   * stays on Budget, which explains it.
   */
  fun safeToSpendLine(data: BudgetData, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String? {
    val book = BudgetBook(data, zone, null)
    val cents = book.safeToSpend(today)?.takeIf { it > 0 } ?: return null
    val reason = book.safeToSpendReason(today)?.let { ". $it" } ?: ""
    return "Safe to spend today: ${BudgetText.money(cents)}$reason"
  }

  /**
   * To do's "left this week" figure: what's left this week across the weekly categories, as Budget's Overview says it,
   * or null when no category is weekly, so there's no week to count.
   */
  fun leftThisWeek(data: BudgetData, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val details = BudgetBook(data, zone, null).categoryDetails(today.withDayOfMonth(1), today)
    if (details.none { it.weekCapCents != null }) return null
    return BudgetReport.leftThisWeek(details)
  }

  /** Find anywhere's purchases: every word typed in the merchant or category, newest first. */
  fun find(data: BudgetData, words: String, today: LocalDate, limit: Int, zone: ZoneId = ZoneId.systemDefault()): List<FoundThing> =
    PurchaseSearch.search(data, words, today, limit, zone).map(::found)

  /** A purchase as Find lists it: the merchant's clean name, then "Dec 8, $12.50" (the PC's "Budget, Dec 8, $12.50"). */
  fun found(row: SpendingRow): FoundThing =
    FoundThing(FoundPage.Budget, MerchantName.clean(row.title), "${BudgetText.short(row.date)}, ${BudgetText.money(row.amountCents)}", FoundTarget.Purchase(row.id))

  /** The month and category a counted purchase shows under, or null if it isn't on the budget. */
  fun place(data: BudgetData, purchaseId: Long, zone: ZoneId = ZoneId.systemDefault()): PurchasePlace? =
    BudgetBook(data, zone, null).spending(LocalDate.MIN, LocalDate.MAX).firstOrNull { it.id == purchaseId }?.let { PurchasePlace(it.date.withDayOfMonth(1), it.category) }
}
