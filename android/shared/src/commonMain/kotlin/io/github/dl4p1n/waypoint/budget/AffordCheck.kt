package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.LocalDate

/** Everything needed to work out a purchase. [checkingSeenOn] is the last day the balance was known for sure, and [numbers] the checking minimum and cushion target in use. */
data class AffordRequest(
  val priceCents: Long,
  val today: LocalDate,
  val checking: BudgetAccount?,
  val checkingSeenOn: LocalDate?,
  val schedule: List<ScheduledItem>,
  val cards: List<BudgetAccount>,
  val received: List<PayDeposit>? = null,
  val cardName: String? = null,
  val cushion: BudgetAccount? = null,
  val safeToSpendCents: Long? = null,
  val goal: SavingsGoalStatus? = null,
  val numbers: MoneyNumbers = MoneyNumbers.USUAL,
)

/**
 * [lowestCents] is the low point from the day the purchase reaches checking to the end of the forecast, or null without
 * a checking balance. [offGoal] is true when what's left after the savings goal's share would be under the checking minimum.
 */
data class AffordAnswer(val lowestCents: Long?, val payday: LocalDate?, val underFloor: Boolean, val text: String, val offGoal: Boolean = false)

/**
 * "Can I afford this?", ported from the PC's AffordCheck. It answers yes or no in its first line, then shows what a
 * purchase would do to checking, and what it rests on after a blank line. It sticks to the user's own balances,
 * minimums and the 30% card share, and never touches investing, debt or credit decisions. The price is always set
 * against money: checking's lowest point from the day the purchase reaches it, which is today, or the autopay that
 * takes it for one on a card, through the whole forecast and not only up to payday.
 */
object AffordCheck {
  private const val MAX_ASSUMPTIONS = 4

  /**
   * A checking balance older than this many days makes the answer rough. A bill that fell due is counted as still to
   * come out for the same days ([DueNow]).
   */
  const val STALE_DAYS = 3

  fun check(request: AffordRequest): AffordAnswer {
    val checking = request.checking
      ?: return AffordAnswer(null, null, false, "I don't have a checking balance yet. Type one, such as \"checking is at \$400\", and I can work it out.")

    val today = request.today
    val card = request.cardName?.let { name -> BudgetAccount.named(request.cards, name) { it.name }.firstOrNull() }

    // The purchase as the forecast sees it: out of checking today, or on its card today, which its autopay then takes.
    val purchase = ScheduledItem("This purchase", -request.priceCents, emptyList(), pattern = PayPattern.Once, anchor = today, account = card?.name, owed = setOf(today))
    val reaches = card?.let { BudgetMath.autopayFor(it, today, today) } ?: today
    val days = maxOf(BudgetMath.FORECAST_DAYS, (reaches.toEpochDay() - today.toEpochDay()).toInt())
    val end = today.plusDays(days.toLong())
    val expected = BudgetMath.flows(today, days, request.schedule, request.cards, request.received)
    val bought = BudgetMath.flows(today, days, request.schedule + purchase, request.cards, request.received)
    val low = BudgetMath.lowest(checking.balanceCents, bought, reaches, end)
    val already = BudgetMath.lowest(checking.balanceCents, expected, reaches, end)
    val outlook = BudgetMath.untilPayday(checking.balanceCents, today, request.schedule, request.cards, request.received)
    val beforePayday = outlook.lowestCents - request.priceCents
    val lowest = low.first

    val minimumCents = request.numbers.checkingMinimumCents
    val minimum = money(minimumCents)
    val overSafe = request.safeToSpendCents != null && request.priceCents > request.safeToSpendCents
    val safeLine = "It's more than today's ${money(maxOf(request.safeToSpendCents ?: 0, 0))} safe to spend."
    val goalLine = request.goal?.let { goalLine(it, lowest, minimumCents, today) }
    val offGoal = request.goal != null && goalLine != null &&
      lowest >= minimumCents && lowest - request.goal.setAsideCents < minimumCents

    // The answer comes first, in one line, then a few short facts, then what it rests on.
    val facts = mutableListOf(if (card == null) inCash(outlook, beforePayday, low, bought) else onCard(card, today, reaches, low))
    dueLine(expected, today)?.let { facts += it }
    if (card != null) cardShare(card, request.priceCents, today)?.let { facts += it }

    val dip = if (reaches > today) BudgetMath.lowest(checking.balanceCents, expected, today, reaches.minusDays(1)) else null
    val verdict: String
    if (lowest < minimumCents) {
      verdict = if (already.first < minimumCents) {
        // Checking was heading under without it, so the purchase isn't what's blamed.
        if (already.second == today) {
          "No. Checking is already under your $minimum checking minimum without it."
        } else {
          "No. Checking already dips to ${money(already.first)} on ${short(already.second)}, under your $minimum checking minimum, without it."
        }
      } else {
        val afterPayday = card == null && outlook.payday != null && lowest < beforePayday
        val fits = if (afterPayday && beforePayday >= minimumCents) "It fits before payday, but checking" else "Checking"
        val on = if (low.second > today && (card != null || afterPayday)) " on ${short(low.second)}" else ""
        "No, not comfortably. $fits would go ${money(minimumCents - lowest)} under your $minimum checking minimum$on."
      }
      if (overSafe) facts += safeLine
    } else if (dip != null && dip.first < minimumCents) {
      verdict = if (dip.second == today) {
        "Yes, but it's tight. Checking is already under your $minimum checking minimum, before it comes out."
      } else {
        "Yes, but it's tight. Checking already dips to ${money(dip.first)} on ${short(dip.second)}, under your $minimum checking minimum, before it comes out."
      }
    } else if (overSafe) {
      verdict = "Yes, but it's tight. $safeLine"
    } else if (offGoal) {
      verdict = "Yes, but it's tight. It leaves less than the savings goal needs."
    } else {
      verdict = "Yes. Checking stays above your $minimum checking minimum."
    }

    val target = request.numbers.cushionTargetCents
    request.cushion?.takeIf { target > 0 && it.balanceCents < target }?.let {
      facts += "Your cushion is ${money(target - it.balanceCents)} short of ${money(target)}."
    }
    if (goalLine != null) facts += goalLine

    // What it rests on runs to payday, or to the low point when that's later. With no payday it's the whole forecast.
    val through = outlook.payday?.let { if (it.date > low.second) it.date else low.second } ?: end
    val details = "${assumptions(expected, through)} ${incomplete(request)}"
    val text = "$verdict\n${facts.joinToString("\n") { "• $it" }}\n\n$details"
    return AffordAnswer(lowest, outlook.payday?.date, lowest < minimumCents, text, offGoal)
  }

  /** What the savings goal's share does to the low point. Nothing is said without a date, or once it's met. */
  private fun goalLine(goal: SavingsGoalStatus, lowest: Long, minimumCents: Long, today: LocalDate): String? {
    val by = goal.goal.by
    if (goal.isMet || goal.setAsideCents <= 0 || by == null) return null
    val whenText = when {
      by <= today -> "now"
      goal.nextPayday != null -> "before payday on ${short(goal.nextPayday)}"
      else -> "this month"
    }
    val after = lowest - goal.setAsideCents
    val line = "To stay on track for ${money(goal.goal.targetCents)} saved by ${short(by)}, about ${money(goal.setAsideCents)} would go to savings $whenText, leaving checking at about ${money(after)}."
    return if (lowest >= minimumCents && after < minimumCents) {
      "$line That's under your checking minimum, so buying it would push the savings goal back."
    } else {
      line
    }
  }

  /** Checking before payday, and the lower point after it when a bill takes the paycheck. */
  private fun inCash(outlook: PaydayOutlook, beforePayday: Long, low: Pair<Long, LocalDate>, flows: List<CashFlow>): String {
    val payday = outlook.payday
      ?: return "If you buy it, checking would get as low as about ${money(low.first)}. I don't have a paycheck in the next ${BudgetMath.FORECAST_DAYS} days."

    val before = "If you buy it, checking would be about ${money(beforePayday)} before payday on ${short(payday.date)}"
    return if (low.first < beforePayday) "$before, then about ${money(low.first)} on ${short(low.second)}${after(flows, low.second)}." else "$before."
  }

  /**
   * A card charge reaches checking at the autopay for the statement it lands on, and the low point is taken from then
   * on. A card with no autopay day has no such day, so the price is counted as coming out of checking now.
   */
  private fun onCard(card: BudgetAccount, today: LocalDate, reaches: LocalDate, low: Pair<Long, LocalDate>): String {
    if (card.autopayDay == null) {
      val on = if (low.second == today) "" else " on ${short(low.second)}"
      return "On ${card.name} I don't know when it's paid, so it's counted as coming out of checking now. Checking would get as low as about ${money(low.first)}$on. Set the card's autopay day under Set a card limit to count it on the right day."
    }

    val statement = if (reaches == BudgetMath.autopayFor(card, today)) "it" else "it lands on the next statement and"
    return "On ${card.name} $statement comes out with the ${short(reaches)} autopay, and checking would get as low as about ${money(low.first)} on ${short(low.second)}."
  }

  /** The biggest thing leaving checking on a day, to say what takes it to its low point. */
  private fun after(flows: List<CashFlow>, day: LocalDate): String =
    flows.filter { it.date == day && it.cents < 0 && it.dueOn == null }.minByOrNull { it.cents }?.let { " after ${it.label}" } ?: ""

  /** The bills and autopays that fell due and are counted as still to come out, said plainly. */
  private fun dueLine(flows: List<CashFlow>, today: LocalDate): String? {
    val due = flows.filter { it.dueOn != null }
    if (due.isEmpty()) return null

    val allToday = due.all { it.dueOn == today }
    val shown = due.take(MAX_ASSUMPTIONS).map { flow ->
      if (allToday) "${flow.label} ${money(-flow.cents)}" else "${flow.label} ${money(-flow.cents)} (${if (flow.dueOn == today) "today" else short(flow.dueOn!!)})"
    }
    val more = if (due.size > MAX_ASSUMPTIONS) ", and ${due.size - MAX_ASSUMPTIONS} more" else ""
    return "${if (allToday) "Due today" else "Due"} and counted as still to come out: ${shown.joinToString(", ")}$more."
  }

  /** What the charge does to the card's share of its limit by the statement close. Null without a limit. */
  private fun cardShare(card: BudgetAccount, priceCents: Long, today: LocalDate): String? {
    val limit = card.limitCents?.takeIf { it > 0 } ?: return null
    val after = card.balanceCents + priceCents
    val whenText = card.closeDay?.let { " when it closes ${short(BudgetMath.nextMonthDay(today, it))}" } ?: ""
    val line = "On ${card.name} that's ${percent(after, limit)}% of its limit$whenText, up from ${percent(card.balanceCents, limit)}%."
    val pay = BudgetMath.payDownTo(after, limit, Decimal.parse("0.30"))
    return if (pay > 0) "$line Paying ${money(pay)} ${if (whenText.isNotEmpty()) "before then" else "first"} keeps it at 30%." else line
  }

  /** Math.Round on a decimal: half to even. */
  private fun percent(cents: Long, limit: Long): Int = BudgetText.divide(BudgetText.dec(cents * 100), BudgetText.dec(limit)).setScale(0, RoundingMode.HALF_EVEN).toInt()

  /** What's expected after today, through a day. What fell due and is counted has its own line. */
  private fun assumptions(expected: List<CashFlow>, through: LocalDate): String {
    val flows = expected.filter { it.dueOn == null && it.date <= through }
    if (flows.isEmpty()) return "Nothing else is scheduled before then."
    val shown = flows.take(MAX_ASSUMPTIONS).map { flow ->
      if (flow.cents > 0) "${flow.label} ${money(flow.cents)} expected ${short(flow.date)}" else "${flow.label} ${money(-flow.cents)} on ${short(flow.date)}"
    }
    val more = if (flows.size > MAX_ASSUMPTIONS) ", and ${flows.size - MAX_ASSUMPTIONS} more" else ""
    return "That assumes these happen: ${shown.joinToString(", ")}$more."
  }

  private fun incomplete(request: AffordRequest): String {
    val seen = request.checkingSeenOn
    return if (seen != null && request.today.toEpochDay() - seen.toEpochDay() > STALE_DAYS) {
      "Checking was last confirmed ${short(seen)}, and I only know the bills and purchases that reached me, so treat this as rough."
    } else {
      "I only know the bills and purchases that reached me."
    }
  }

  private fun short(date: LocalDate): String = BudgetText.short(date)

  private fun money(cents: Long): String = BudgetText.money(cents)
}
