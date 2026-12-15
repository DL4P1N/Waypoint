package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/**
 * Plain feedback on spending against the user's own caps, worked out locally from their purchases. Ported from the
 * PC's BudgetCoach, which is local rules only.
 */
object BudgetCoach {
  private const val MONTHS_COMPARED = 3
  private const val MIN_PURCHASES_FOR_MONTH = 10
  private const val MIN_DAYS_FOR_PACE = 7

  fun review(today: LocalDate, categories: List<BudgetCategory>, spending: List<SpendingRow>): ReportSection {
    val counted = spending.filter { !it.oneOff }
    val thisMonth = today.withDayOfMonth(1)
    val months = (1..MONTHS_COMPARED).map { thisMonth.minusMonths(it.toLong()) }.filter { inMonth(counted, it).size >= MIN_PURCHASES_FOR_MONTH }

    val lines = mutableListOf<String>()
    lines += pace(today, thisMonth, categories, counted)

    if (months.isNotEmpty()) {
      val month = months[0]
      val rows = inMonth(counted, month)
      val planned = categories.sumOf { it.monthlyCents ?: 0 }
      val total = rows.sumOf { it.netCents }
      if (planned > 0) lines += "${name(month)} total: ${money(total)} against your ${money(planned)} budget."

      val over = overCaps(month, months, categories, counted)
      lines += over
      underused(months, categories, counted, over.isNotEmpty())?.let { lines += it }
    }
    return ReportSection("SPENDING REVIEW", lines.map { ReportRow(it, "") })
  }

  /** The single most useful change, in one short line. Null if nothing's over. */
  fun tip(today: LocalDate, categories: List<BudgetCategory>, spending: List<SpendingRow>): String? {
    val counted = spending.filter { !it.oneOff }
    val thisMonth = today.withDayOfMonth(1)
    val reviewed = (1..MONTHS_COMPARED).map { thisMonth.minusMonths(it.toLong()) }.firstOrNull { inMonth(counted, it).size >= MIN_PURCHASES_FOR_MONTH } ?: return null

    val rows = inMonth(counted, reviewed)
    val worst = categories.filter { (it.monthlyCents ?: 0) > 0 }
      .map { it to spent(rows, it.name) - it.monthlyCents!! }
      .filter { it.second > 0 }
      .sortedByDescending { it.second }
      .firstOrNull() ?: return null

    val purchases = rows.filter { isIn(it, worst.first.name) && it.netCents > 0 }
    val average = maxOf(spent(rows, worst.first.name) / maxOf(purchases.size, 1), 1)
    val fewer = ceilDiv(worst.second, average)
    val word = if (fewer == 1L) "purchase" else "purchases"
    return "${worst.first.name} was ${money(worst.second)} over in ${name(reviewed)}. $fewer fewer $word would have kept it within budget."
  }

  private const val PATTERN_DAYS = 30
  private const val MIN_LATE_PURCHASES = 3
  private const val MIN_SMALL_PURCHASES = 8
  private const val SMALL_PURCHASE_CENTS = 1000L
  private val lateStarts = LocalTime(22, 0)
  private val lateEnds = LocalTime(5, 0)

  /** Look for patterns: late purchases, small ones that add up, and caps already passed this month. */
  fun patterns(today: LocalDate, categories: List<BudgetCategory>, spending: List<SpendingRow>): List<String> {
    val counted = spending.filter { !it.oneOff && it.netCents > 0 }
    val recent = counted.filter { it.date > today.minusDays(PATTERN_DAYS.toLong()) && it.date <= today }
    val lines = mutableListOf<String>()

    val timed = recent.filter { it.at != null }
    val late = timed.filter { it.at!! >= lateStarts || it.at < lateEnds }
    if (late.size >= MIN_LATE_PURCHASES) {
      lines += "${late.size} of your ${timed.size} typed purchases in the last $PATTERN_DAYS days came after 10 PM, ${money(late.sumOf { it.netCents })} in all."
    }

    val small = recent.filter { it.netCents < SMALL_PURCHASE_CENTS }
    if (small.size >= MIN_SMALL_PURCHASES) {
      lines += "${small.size} purchases under ${money(SMALL_PURCHASE_CENTS)} in the last $PATTERN_DAYS days added up to ${money(small.sumOf { it.netCents })}."
    }

    val thisMonth = inMonth(counted, today.withDayOfMonth(1))
    lines += categories.filter { it.monthlyCents != null && spent(thisMonth, it.name) > it.monthlyCents }
      .map { "${it.name} is at ${money(spent(thisMonth, it.name))} of ${money(it.monthlyCents!!)} this month." }

    if (lines.isEmpty()) lines += "Nothing stands out in the last $PATTERN_DAYS days."
    lines += "Card and bank imports only carry dates, so time of day comes from typed purchases alone."
    return lines
  }

  private fun pace(today: LocalDate, month: LocalDate, categories: List<BudgetCategory>, counted: List<SpendingRow>): List<String> {
    if (today.day < MIN_DAYS_FOR_PACE) return emptyList()
    val days = today.lengthOfMonth()
    return categories.filter { (it.monthlyCents ?: 0) > 0 }.mapNotNull { category ->
      val spent = spent(inMonth(counted, month), category.name)
      val projected = spent * days / today.day
      // Over the cap by more than a tenth: projected > cap * 1.1, worked out exactly.
      if (projected * 10 > category.monthlyCents!! * 11) {
        "${category.name} is on pace for about ${money(projected)} this month, against ${money(category.monthlyCents)}."
      } else {
        null
      }
    }
  }

  private fun overCaps(month: LocalDate, months: List<LocalDate>, categories: List<BudgetCategory>, counted: List<SpendingRow>): List<String> {
    val over = categories.filter { it.monthlyCents != null }
      .map { it to spent(inMonth(counted, month), it.name) }
      .filter { it.second > it.first.monthlyCents!! }
      .sortedByDescending { it.second - it.first.monthlyCents!! }

    return over.map { (category, spent) ->
      val cap = category.monthlyCents!!
      val purchases = inMonth(counted, month).filter { isIn(it, category.name) && it.netCents > 0 }
      var line = "${category.name}: ${money(spent)} against ${money(cap)} in ${name(month)}."

      if (cap > 0 && purchases.isNotEmpty()) {
        val average = spent / purchases.size
        val fewer = ceilDiv(spent - cap, maxOf(average, 1))
        line += " $fewer fewer of your ${purchases.size} purchases, at about ${money(average)} each, would close the gap."
      }

      val top = purchases.groupBy { MerchantName.clean(it.title) }.entries.sortedByDescending { entry -> entry.value.sumOf { it.netCents } }.firstOrNull()
      if (top != null && top.value.size > 1 && !top.key.equals(category.name, ignoreCase = true)) {
        line += " The biggest share was ${top.key}, ${money(top.value.sumOf { it.netCents })} across ${top.value.size}."
      }

      if (cap > 0 && months.size == MONTHS_COMPARED && months.all { spent(inMonth(counted, it), category.name) > cap }) {
        val average = months.sumOf { spent(inMonth(counted, it), category.name) } / months.size
        line += " It's been over all ${months.size} months, averaging ${money(average)}. Want to set a budget for this?"
      }
      line
    }
  }

  /** Categories that used well under their cap, in one line. One with nothing spent at all says nothing. */
  private fun underused(months: List<LocalDate>, categories: List<BudgetCategory>, counted: List<SpendingRow>, anyOver: Boolean): String? {
    val under = categories.filter { (it.monthlyCents ?: 0) > 0 }
      .map { category -> category to months.sumOf { spent(inMonth(counted, it), category.name) } / months.size }
      .filter { it.second > 0 && it.second * 2 < it.first.monthlyCents!! }
    if (under.isEmpty()) return null

    val room = if (anyOver) ", so there's room to move some of that to a category that runs over" else ""
    if (under.size == 1) {
      val (category, average) = under[0]
      return "${category.name} averaged ${money(average)} of ${money(category.monthlyCents!!)}$room."
    }
    val names = under.map { it.first.name }
    val list = "${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    return "$list each used less than half of their budget$room."
  }

  /** Math.Ceiling((decimal)a / b) for the positive amounts it's used on. */
  private fun ceilDiv(numerator: Long, denominator: Long): Long = (numerator + denominator - 1) / denominator

  private fun inMonth(rows: List<SpendingRow>, month: LocalDate): List<SpendingRow> = rows.filter { it.date.year == month.year && it.date.monthValue == month.monthValue }

  private fun spent(rows: List<SpendingRow>, category: String): Long = rows.filter { isIn(it, category) }.sumOf { it.netCents }

  private fun isIn(row: SpendingRow, category: String): Boolean = row.category.equals(category, ignoreCase = true)

  private fun name(month: LocalDate): String = BudgetText.monthName(month)

  private fun money(cents: Long): String = BudgetText.money(cents)
}
