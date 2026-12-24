package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * What the budget adds to the morning briefing and the Sunday summary, with the PC's figures and words (Briefing.Build,
 * CheckBriefing and CheckWeeklyReset): safe to spend with balances not updated lately, what needs attention, and the
 * first lines of the spending review.
 *
 * The iPhone writes a summary days before it goes out. Its figures are then worked out for the day it's for from
 * what's known now, and [asOf] is the day they were read, which the lines say, so an old figure never passes for
 * today's. It's null for a summary that goes out the day it was written.
 */
data class SummaryMoney(
  val safeToSpendCents: Long?,
  val staleBalances: String?,
  val attention: List<String>,
  val review: List<String> = emptyList(),
  val asOf: LocalDate? = null,
) {
  /** "Safe to spend today: $12.00. Checking last set 9 days ago", or null without a monthly budget. */
  val safeToSpendLine: String?
    get() =
      safeToSpendCents?.let { cents ->
        "Safe to spend today: ${BudgetText.money(cents)}${asOf?.let { " (as of ${BudgetText.short(it)})" } ?: ""}${staleBalances?.let { ". $it" } ?: ""}"
      }

  /** What needs attention, then the review, under the day they're from when that isn't the day they're read. */
  val lines: List<String>
    get() {
      val all = attention + review
      return if (asOf == null || all.isEmpty()) all else listOf("Budget as of ${BudgetText.short(asOf)}:") + all
    }

  companion object {
    /** How many of the review's lines go in the Sunday summary, as the PC's ReviewLinesInReset. */
    const val REVIEW_LINES = 2

    /** The figures for a summary that goes out [at], written [today]. The review is only read for the [week]'s. */
    fun read(data: BudgetData, at: LocalDateTime, today: LocalDate, zone: TimeZone, week: Boolean): SummaryMoney {
      val book = BudgetBook(data, zone, at)
      val day = at.date
      return SummaryMoney(
        safeToSpendCents = if (week) null else book.safeToSpend(day),
        staleBalances = if (week) null else book.staleBalances(day),
        attention = BudgetReport.attention(book.budgetReport(day)),
        review = if (week) book.spendingReview(day).rows.take(REVIEW_LINES).map { it.label } else emptyList(),
        asOf = today.takeIf { it != day },
      )
    }
  }
}
