package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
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

/** [lowestCents] is the low point if it's bought, or null without a checking balance. */
data class AffordAnswer(val lowestCents: Long?, val payday: LocalDate?, val underFloor: Boolean, val text: String, val offGoal: Boolean = false)

/**
 * "Can I afford this?", ported from the PC's AffordCheck. It answers yes or no in its first line, then shows what a
 * purchase would do to checking, and what it rests on after a blank line. It sticks to the user's own balances,
 * minimums and the 30% card share, and never touches investing, debt or credit decisions.
 */
object AffordCheck {
  private const val MAX_ASSUMPTIONS = 4
  private const val STALE_DAYS = 3

  fun check(request: AffordRequest): AffordAnswer {
    val checking = request.checking
      ?: return AffordAnswer(null, null, false, "I don't have a checking balance yet. Type one, such as \"checking is at \$400\", and I can work it out.")

    val card = request.cardName?.let { name -> BudgetAccount.named(request.cards, name) { it.name }.firstOrNull() }
    val outlook = BudgetMath.untilPayday(checking.balanceCents, request.today, request.schedule, request.cards, request.received)
    val (lowest, headline) = if (card == null) inCash(request, outlook) else onCard(request, checking, card)

    val minimumCents = request.numbers.checkingMinimumCents
    val minimum = money(minimumCents)
    val overSafe = request.safeToSpendCents != null && request.priceCents > request.safeToSpendCents
    val safeLine = "It's more than today's ${money(maxOf(request.safeToSpendCents ?: 0, 0))} safe to spend."
    val goalLine = request.goal?.let { goalLine(it, lowest, minimumCents, request.today) }
    val offGoal = request.goal != null && goalLine != null &&
      lowest >= minimumCents && lowest - request.goal.setAsideCents < minimumCents

    val facts = mutableListOf(headline)
    if (card != null) cardShare(card, request.priceCents, request.today)?.let { facts += it }

    val verdict: String
    if (lowest < minimumCents) {
      verdict = "No, not comfortably. Checking would go ${money(minimumCents - lowest)} under your $minimum checking minimum."
      if (overSafe) facts += safeLine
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

    val details = "${assumptions(outlook)} ${incomplete(request)}"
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

  private fun inCash(request: AffordRequest, outlook: PaydayOutlook): Pair<Long, String> {
    val lowest = outlook.lowestCents - request.priceCents
    val payday = outlook.payday
    return if (payday != null) {
      lowest to "If you buy it, checking would be about ${money(lowest)} before payday on ${short(payday.date)}."
    } else {
      lowest to "If you buy it, checking would get as low as about ${money(lowest)}. I don't have a paycheck in the next ${BudgetMath.FORECAST_DAYS} days."
    }
  }

  /** A card charge reaches checking at the autopay for the statement it lands on. */
  private fun onCard(request: AffordRequest, checking: BudgetAccount, card: BudgetAccount): Pair<Long, String> {
    val before = BudgetMath.forecast(checking.balanceCents, request.today, BudgetMath.FORECAST_DAYS, request.schedule, request.cards, request.received)
    val autopayDay = card.autopayDay
      ?: return before.lowestCents to "On ${card.name} it won't touch checking until you pay it. Checking stays at about ${money(before.lowestCents)} at its lowest. Set the card's autopay day under Set a card limit to count it."

    val autopay = BudgetMath.nextMonthDay(request.today.plusDays(1), autopayDay)
    val closeDay = card.closeDay
    if (closeDay != null && BudgetMath.nextMonthDay(request.today, closeDay) > autopay) {
      return before.lowestCents to
        "On ${card.name} it lands on the next statement, after the ${short(autopay)} autopay, so checking stays at about ${money(before.lowestCents)} at its lowest until then."
    }

    val charged = request.cards.map { if (it.name == card.name) it.copy(balanceCents = it.balanceCents + request.priceCents) else it }
    val after = BudgetMath.forecast(checking.balanceCents, request.today, BudgetMath.FORECAST_DAYS, request.schedule, charged, request.received)
    return after.lowestCents to
      "On ${card.name} it comes out with the ${short(autopay)} autopay, and checking would get as low as about ${money(after.lowestCents)} on ${short(after.lowestOn)}."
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

  private fun assumptions(outlook: PaydayOutlook): String {
    val flows = (listOfNotNull(outlook.payday) + outlook.bills).sortedBy { it.date }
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
