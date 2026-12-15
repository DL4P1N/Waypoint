package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import kotlinx.datetime.LocalDate

/** Net worth on one day, with each account's balance. Cards are what's owed, as a positive amount. */
data class NetWorthSnapshot(val day: LocalDate, val assetsCents: Long, val owedCents: Long, val parts: Map<String, Long>) {
  val netCents: Long get() = assetsCents - owedCents

  companion object {
    /** The same figures the Budget page shows: everything but cards is an asset, and cards are owed. */
    fun from(day: LocalDate, accounts: List<BudgetAccount>): NetWorthSnapshot = NetWorthSnapshot(
      day,
      accounts.filter { it.kind != AccountKind.Card }.sumOf { it.balanceCents },
      accounts.filter { it.kind == AccountKind.Card }.sumOf { it.balanceCents },
      accounts.groupBy { it.name }.mapValues { (_, group) -> group.sumOf { it.balanceCents } },
    )
  }
}

/** Net worth over time, from the snapshots kept each day the budget is looked at. */
object NetWorthTrend {
  const val MONTHS_SHOWN = 6

  /** The last snapshot of each month, newest first, with the change from the month before when there is one. */
  fun byMonth(snapshots: List<NetWorthSnapshot>, months: Int = MONTHS_SHOWN): ReportSection {
    val ends = snapshots.groupBy { it.day.year to it.day.monthValue }
      .map { (_, group) -> group.reduce { best, next -> if (next.day > best.day) next else best } }
      .sortedBy { it.day }

    val rows = mutableListOf<ReportRow>()
    var index = ends.size - 1
    while (index >= 0 && rows.size < months) {
      val end = ends[index]
      val change = if (index > 0) "  (${signed(end.netCents - ends[index - 1].netCents)})" else ""
      rows += ReportRow("${BudgetText.monthYear(end.day)}, as of ${BudgetText.short(end.day)}", "${BudgetText.money(end.netCents)}$change")
      index--
    }
    return ReportSection("NET WORTH BY MONTH", rows)
  }

  /** Snapshot values in date order, for a small line. Empty with fewer than two, since one point isn't a trend. */
  fun line(snapshots: List<NetWorthSnapshot>): List<Long> = if (snapshots.size < 2) emptyList() else snapshots.sortedBy { it.day }.map { it.netCents }

  /** A change with its sign, such as +$40.00 or -$12.50. */
  fun signed(cents: Long): String = if (cents < 0) "-${BudgetText.money(-cents)}" else "+${BudgetText.money(cents)}"
}

/**
 * One month at a glance: spending by category against the month before, income, and how net worth moved. Only
 * figures already kept are used, and anything that can't be known is said plainly.
 */
object MonthlySummary {
  fun build(
    month: LocalDate,
    today: LocalDate,
    categories: List<BudgetCategory>,
    spending: List<SpendingRow>,
    deposits: List<PayDeposit>,
    otherIncome: List<OtherIncome>,
    snapshots: List<NetWorthSnapshot>,
  ): List<ReportSection> {
    val start = month.withDayOfMonth(1)
    val last = start.plusMonths(1).minusDays(1)
    val through = if (today < last) today else last
    val before = start.minusMonths(1)
    val monthName = BudgetText.monthName(start)
    val beforeName = BudgetText.monthName(before)

    val now = totals(spending, start, last)
    val then = totals(spending, before, start.minusDays(1))
    fun valueOf(totals: List<Pair<String, Long>>, name: String): Long? = totals.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    val names = BudgetText.distinctIgnoringCase(categories.map { it.name } + now.map { it.first } + then.map { it.first })
      .filter { valueOf(now, it) != null || valueOf(then, it) != null }

    val spent = names.map { name ->
      ReportRow(name, "${BudgetText.money(valueOf(now, name) ?: 0)}  ($beforeName ${BudgetText.money(valueOf(then, name) ?: 0)})")
    }.toMutableList()
    val total = now.sumOf { it.second }
    val totalBefore = then.sumOf { it.second }
    spent += ReportRow("Total", "${BudgetText.money(total)}  ($beforeName ${BudgetText.money(totalBefore)})")

    val pay = deposits.filter { it.receivedOn >= start && it.receivedOn <= last }
    val other = otherIncome.filter { it.date >= start && it.date <= last }
    val income = mutableListOf<ReportRow>()
    if (pay.isNotEmpty()) income += ReportRow(if (pay.size == 1) "1 paycheck" else "${pay.size} paychecks", BudgetText.money(pay.sumOf { it.cents }))
    if (other.isNotEmpty()) income += ReportRow("Other income", BudgetText.money(other.sumOf { it.amountCents }))
    income += if (pay.size + other.size > 0) {
      ReportRow("Total", BudgetText.money(pay.sumOf { it.cents } + other.sumOf { it.amountCents }))
    } else {
      ReportRow("No paychecks or other income recorded", "")
    }

    return listOf(
      ReportSection(if (through < last) "SPENT IN ${monthName.uppercase()} SO FAR" else "SPENT IN ${monthName.uppercase()}", spent),
      ReportSection("INCOME", income),
      ReportSection("NET WORTH", netWorthRows(snapshots, start, through)),
    )
  }

  /** The change from the last snapshot before the month, or the month's first one, to the latest one in it. */
  private fun netWorthRows(snapshots: List<NetWorthSnapshot>, start: LocalDate, through: LocalDate): List<ReportRow> {
    val ordered = snapshots.filter { it.day <= through }.sortedBy { it.day }
    val end = ordered.lastOrNull { it.day >= start }
    val from = ordered.lastOrNull { it.day < start } ?: ordered.firstOrNull { it.day >= start }
    if (end == null || from == null || from.day == end.day) {
      return listOf(ReportRow(
        if (end == null) "Not tracked for this month" else "Only one day tracked so far, ${BudgetText.short(end.day)}",
        if (end == null) "" else BudgetText.money(end.netCents),
      ))
    }
    return listOf(
      ReportRow(BudgetText.short(from.day), BudgetText.money(from.netCents)),
      ReportRow(BudgetText.short(end.day), BudgetText.money(end.netCents)),
      ReportRow("Change", NetWorthTrend.signed(end.netCents - from.netCents)),
    )
  }

  /** Spending by category in a span, as the caps count it: one-offs left out and repayments taken off. */
  private fun totals(spending: List<SpendingRow>, from: LocalDate, through: LocalDate): List<Pair<String, Long>> =
    BudgetText.groupIgnoringCase(spending.filter { !it.oneOff && it.date >= from && it.date <= through }) { it.category }
      .map { (name, rows) -> name to rows.sumOf { it.netCents } }
}

/** Which spending helps have made a difference, from what's already kept. Ported from the PC's SpendingOutcomes. */
object SpendingOutcomes {
  const val TITLE = "WHAT'S HELPING"

  /** Fewer than this many decisions, or months over a cap, isn't enough to say anything. */
  const val MIN_CASES = 3

  /** The same bar the spending review uses for a month to count. */
  const val MIN_PURCHASES_FOR_MONTH = 10

  /** How far back the cap months are looked at. */
  const val MONTHS_BACK = 12

  const val BOUGHT = "bought"
  const val SKIPPED = "skipped"

  /** What the page shows while nothing can be told yet. */
  const val NOT_YET = "This fills in after a few months."

  /** The full lines. StartedOn is when Waypoint was first used, since a month before it couldn't have been helped. */
  fun build(today: LocalDate, settled: List<SettledWait>, categories: List<BudgetCategory>, spending: List<SpendingRow>, startedOn: LocalDate?): ReportSection {
    val lines = mutableListOf(waitLine(settled))
    lines += capLines(today, categories, spending, startedOn)
    lines += "Can I afford this? checks and purchase alerts aren't kept, so there's nothing to measure for them."
    return ReportSection(TITLE, lines.map { ReportRow(it, "") })
  }

  /** The section as the Spending review page shows it: only lines with something to report, or one short line. */
  fun forPage(full: ReportSection): ReportSection {
    val results = full.rows.filter { !isWaiting(it.label) }
    return if (results.isNotEmpty()) full.copy(rows = results) else ReportSection(full.title, listOf(ReportRow(NOT_YET, "")))
  }

  private fun isWaiting(line: String): Boolean =
    line.contains("not enough yet") || line.contains("nothing decided yet") || line.startsWith("Can I afford this? checks")

  private fun waitLine(settled: List<SettledWait>): String {
    val bought = settled.count { isDecision(it, BOUGHT) }
    val skipped = settled.filter { isDecision(it, SKIPPED) }
    val decided = bought + skipped.size
    val unsaid = settled.size - decided
    val more = when (unsaid) { 0 -> ""; 1 -> " 1 more came off without saying which."; else -> " $unsaid more came off without saying which." }

    if (decided < MIN_CASES) {
      return if (decided == 0 && unsaid == 0) {
        "Wait list: nothing decided yet, so there's no way to tell if waiting helps."
      } else {
        "Wait list: not enough yet. ${count(decided, "decision")} so far, and it takes $MIN_CASES to say anything.$more"
      }
    }
    if (skipped.isEmpty()) return "Wait list: you bought all $decided things you parked, so waiting hasn't changed what you buy yet.$more"
    val saved = skipped.sumOf { it.priceCents }
    return "Wait list: you let go of ${skipped.size} of the $decided things you parked, about ${BudgetText.money(saved)} not spent.$more"
  }

  private fun capLines(today: LocalDate, categories: List<BudgetCategory>, spending: List<SpendingRow>, startedOn: LocalDate?): List<String> {
    val counted = spending.filter { !it.oneOff }
    val thisMonth = today.withDayOfMonth(1)
    val started = startedOn?.withDayOfMonth(1) ?: thisMonth
    val cases = mutableListOf<Triple<String, Long, Long>>()

    // A month over its cap shows in the review all through the next month, so the next month is the one to compare.
    for (back in 2..MONTHS_BACK + 1) {
      val month = thisMonth.minusMonths(back.toLong())
      val after = month.plusMonths(1)
      if (after < started || inMonth(counted, month).size < MIN_PURCHASES_FOR_MONTH || inMonth(counted, after).size < MIN_PURCHASES_FOR_MONTH) continue
      for (category in categories.filter { (it.monthlyCents ?: 0) > 0 }) {
        val spent = spent(counted, month, category.name)
        if (spent > category.monthlyCents!!) cases += Triple(category.name, spent, spent(counted, after, category.name))
      }
    }

    if (cases.size < MIN_CASES) {
      return listOf("Spending review: not enough yet. It takes $MIN_CASES months over budget, each followed by a full month, and there ${if (cases.size == 1) "is 1" else "are ${cases.size}"} so far.")
    }

    val lower = cases.count { it.third < it.second }
    val change = cases.sumOf { it.second - it.third }
    val names = BudgetText.distinctIgnoringCase(cases.map { it.first }).joinToString(", ")
    val total = when {
      change > 0 -> ", about ${BudgetText.money(change)} less in all"
      change < 0 -> ", though about ${BudgetText.money(-change)} more in all"
      else -> ""
    }
    return listOf(
      "Spending review: after a month over budget, the next month was lower $lower of ${cases.size} times$total ($names).",
      "That compares against today's budgets, and it can't show the review is what made the difference.",
    )
  }

  private fun isDecision(wait: SettledWait, decision: String): Boolean = wait.decision.trim().equals(decision, ignoreCase = true)

  private fun count(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

  private fun inMonth(rows: List<SpendingRow>, month: LocalDate): List<SpendingRow> = rows.filter { it.date.year == month.year && it.date.monthValue == month.monthValue }

  private fun spent(rows: List<SpendingRow>, month: LocalDate, category: String): Long =
    inMonth(rows, month).filter { it.category.equals(category, ignoreCase = true) }.sumOf { it.netCents }
}
