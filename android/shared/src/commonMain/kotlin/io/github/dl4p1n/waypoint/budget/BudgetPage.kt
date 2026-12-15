package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * Everything the Budget page and its forms show, read at once, as the PC's BudgetPage (src/Waypoint.Core/Remote/
 * BudgetContracts.cs). Where each part goes on the page, as the PC's BudgetView shows it:
 *
 * - Overview: [safeToSpend] (hidden when null, so no monthly budget), [safeToSpendReason] under it, [heroNote],
 *   [staleBalances], the attention list from [report] (BudgetReport.attention, then shortAttention, first few), the
 *   week and month cap rows from [thisMonth], and [tip].
 * - Balances: [report] without THIS WEEK, THIS MONTH, UNTIL PAYDAY, WAIT LIST, COMING UP, OTHER INCOME and TRANSFERS;
 *   for a past [month], [cardsAtMonthEnd] instead. Then [trend] (NetWorthTrend.line), [trendMonths] and
 *   [creditScores], current month only. [goal] is the savings goal card.
 * - Purchases: [month], one [CategoryDetail] per category with its rows (search with [PurchaseSearch.matches]).
 * - Until payday: [payLine] (its first part before a blank line is the headline, the rest how it's worked out), then
 *   UNTIL PAYDAY, COMING UP, TRANSFERS and OTHER INCOME from [report].
 * - Spending review: [review], BudgetReport.topMerchants([month]) and SpendingOutcomes.forPage([outcomes]).
 * - Monthly summary: [summary]. Waiting purchases: [waitList] and [defaultWaitHours].
 * - Forms: [payForm] (null with no pay schedule yet), [billsLine], [goalLine], [savingsGoal], [categories], [accounts].
 *
 * - Overview also asks about payment app money: [repayments], each waiting payment with the purchases it might have
 *   paid back, and [answeredRepayments], the last few weeks' answers, which can be changed.
 */
data class BudgetPage(
  val waitList: List<WaitItem>,
  val categories: List<BudgetCategory>,
  val month: List<CategoryDetail>,
  val thisMonth: List<CategoryDetail>,
  val report: List<ReportSection>,
  val review: ReportSection,
  val tip: String?,
  val safeToSpend: Long?,
  val payLine: String,
  val accounts: List<BudgetAccount>,
  val currentAccounts: List<BudgetAccount>,
  val cardsAtMonthEnd: List<ReportRow>,
  val goal: SavingsGoalStatus?,
  val savingsGoal: SavingsGoal?,
  val goalLine: String,
  val summary: List<ReportSection>,
  val trend: List<NetWorthSnapshot>,
  val trendMonths: ReportSection,
  val creditScores: ReportSection,
  val bills: List<String>,
  val billsLine: String,
  val defaultWaitHours: Int,
  val outcomes: ReportSection? = null,
  val payForm: PayScheduleForm? = null,
  val safeToSpendReason: String? = null,
  val staleBalances: String? = null,
  val repayments: List<RepaymentQuestion> = emptyList(),
  val answeredRepayments: List<PaymentAppRepayment> = emptyList(),
) {
  /** The Overview's line under safe to spend. */
  val heroNote: String get() = BudgetReport.heroNote(thisMonth)

  companion object {
    /** How far back the net worth line goes. */
    const val TREND_DAYS = 90

    /** What's shown before anything has been read. */
    val EMPTY = BudgetPage(
      emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), ReportSection("", emptyList()), null, null, "", emptyList(), emptyList(), emptyList(),
      null, null, "", emptyList(), emptyList(), ReportSection("", emptyList()), ReportSection("", emptyList()), emptyList(), "", BudgetMath.WAIT_HOURS,
    )

    /**
     * The page for [month] (its first day). Card balances are as of the month's last day for a past month, and as of
     * [today] otherwise. [zone] reads the moments the PC keeps with an offset (a balance's set time). [now] is the
     * time of day when [today] is the real today: the wait list then says what's ready by the clock, and today's net
     * worth joins the trend, as the PC keeps it. Without it, the day is read as of midnight and nothing is added.
     */
    fun read(data: BudgetData, month: LocalDate, today: LocalDate, zone: TimeZone = TimeZone.currentSystemDefault(), now: LocalDateTime? = null): BudgetPage {
      val book = BudgetBook(data, zone, now?.takeIf { it.date == today })
      val firstOfThisMonth = today.withDayOfMonth(1)
      val monthEnd = if (month >= firstOfThisMonth) today else month.plusMonths(1).minusDays(1)
      val accounts = book.accounts()
      val cards = accounts.filter { it.kind == AccountKind.Card }.map { ReportRow(it.name, BudgetText.money(book.cardBalance(it, monthEnd))) }

      return BudgetPage(
        book.waitList(),
        book.categories(),
        book.categoryDetails(month, today),
        book.categoryDetails(firstOfThisMonth, today),
        book.budgetReport(today),
        book.spendingReview(today),
        book.spendingTip(today),
        book.safeToSpend(today),
        book.describePay(today),
        accounts,
        book.currentAccounts(today),
        cards,
        book.savingsGoalStatus(today),
        book.savingsGoal(),
        book.describeSavingsGoal(today),
        book.monthlySummary(month, today),
        book.netWorthSnapshots(today.minusDays(TREND_DAYS.toLong()), today),
        book.netWorthByMonth(today),
        book.creditScoreSection(),
        book.bills().map { it.label },
        book.describeBills(today),
        book.defaultWaitHours(),
        book.spendingOutcomes(today),
        book.payScheduleForm(today),
        book.safeToSpendReason(today),
        book.staleBalances(today),
        book.waitingRepayments().map { RepaymentQuestion(it, book.repaymentCandidates(it)) },
        book.answeredRepayments(today),
      )
    }

    /** The month as it goes in a path: "2026-12-01". */
    fun monthKey(month: LocalDate): String = month.toString()
  }
}

/**
 * Finding purchases, for Find and the Budget page's search. [search] is the PC's SearchPurchases (Find anywhere):
 * every word typed has to match a purchase's merchant, its cleaned-up name, or its category, newest first. [matches]
 * is the Budget page's own search over one month's rows (BudgetView.Matches), which takes the text whole.
 */
object PurchaseSearch {
  /**
   * Counted purchases from any month whose merchant or category has every word typed, newest first, at most [limit].
   * Blank text finds nothing. [today] is the day the search is made on; like the PC's, it reads every date.
   */
  @Suppress("UNUSED_PARAMETER")
  fun search(data: BudgetData, query: String, today: LocalDate, limit: Int = 50, zone: TimeZone = TimeZone.currentSystemDefault()): List<SpendingRow> {
    val parts = query.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty() || limit <= 0) return emptyList()
    return BudgetBook(data, zone, null).spending(EARLIEST_DAY, LATEST_DAY, newestFirst = true)
      .asSequence()
      .filter { row -> parts.all { part -> matchesPart(row, part) } }
      .take(limit)
      .toList()
  }

  /** Whether a purchase matches the Budget page's search text. Empty text matches everything. */
  fun matches(row: SpendingRow, query: String): Boolean = query.isEmpty() || matchesPart(row, query)

  private fun matchesPart(row: SpendingRow, part: String): Boolean =
    row.category.contains(part, ignoreCase = true) || row.title.contains(part, ignoreCase = true) || MerchantName.clean(row.title).contains(part, ignoreCase = true)
}
