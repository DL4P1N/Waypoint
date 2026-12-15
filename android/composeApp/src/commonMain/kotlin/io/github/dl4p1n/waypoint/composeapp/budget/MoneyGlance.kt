package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.budget.BudgetReport
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.PaymentAppRepayment

/**
 * The budget as Home and the bottom bar glance at it, the Android app's MoneyGlance: safe to spend today while there's
 * some (and why not, otherwise), what's left this week across the weekly categories, and the payments from the
 * payment app that still ask what they were. Read from the Budget page's own state, so it's never a second read.
 */
data class MoneyGlance(
  val safeToSpend: Long? = null,
  val safeReason: String? = null,
  val leftThisWeek: Long? = null,
  val payments: List<PaymentAppRepayment> = emptyList(),
) {
  /** Whether the bar's Budget button gets its red dot: a payment needs an answer. */
  val needsAnswer: Boolean get() = payments.isNotEmpty()

  companion object {
    const val MONEY = "Money"
    const val SAFE_TO_SPEND = "Safe to spend today"
    const val LEFT_THIS_WEEK = "left this week"

    fun of(state: BudgetState): MoneyGlance {
      if (!state.loaded) return MoneyGlance()
      val page = state.page
      return MoneyGlance(
        safeToSpend = page.safeToSpend?.takeIf { it > 0 },
        safeReason = page.safeToSpendReason,
        // The current month's categories, as BudgetLinks.leftThisWeek reads them; none weekly means no week to count.
        leftThisWeek = page.thisMonth.takeIf { details -> details.any { it.weekCapCents != null } }?.let(BudgetReport::leftThisWeek),
        payments = page.repayments.map { it.repayment },
      )
    }

    /** "1 payment to sort out", "3 payments to sort out". */
    fun paymentsLine(count: Int): String = if (count == 1) "1 payment to sort out" else "$count payments to sort out"

    /** "$25.00 from Jordan", and "and 2 more" when several wait. Null with none. */
    fun paymentsDetail(payments: List<PaymentAppRepayment>): String? {
      val first = payments.firstOrNull() ?: return null
      val more = payments.size - 1
      return "${BudgetText.money(first.leftCents)} from ${first.payer}" + if (more > 0) " and $more more" else ""
    }

    /** A figure's whole dollars: "$61". */
    fun dollars(cents: Long): String = BudgetText.money(cents).substringBefore('.')
  }
}
