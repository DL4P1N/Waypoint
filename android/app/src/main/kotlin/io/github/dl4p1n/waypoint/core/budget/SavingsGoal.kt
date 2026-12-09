package io.github.dl4p1n.waypoint.core.budget

import java.time.LocalDate

/**
 * A savings goal the user set. Saved money is what's in savings, cushion, and invested accounts, and StartCents is
 * what they held when the goal was set, so only money added since counts toward it.
 */
data class SavingsGoal(val targetCents: Long, val by: LocalDate?, val setOn: LocalDate, val startCents: Long)

/**
 * How a goal stands today. SetAsideCents is what should go to savings before NextPayday, or this month when there's
 * no paycheck to go on, to reach it in time. It's zero with no date, or once the goal is met.
 */
data class SavingsGoalStatus(
  val goal: SavingsGoal,
  val savedCents: Long,
  val setAsideCents: Long,
  val perPaycheckCents: Long?,
  val perMonthCents: Long?,
  val nextPayday: LocalDate?,
  val hasSavingsAccount: Boolean,
) {
  val leftCents: Long get() = maxOf(goal.targetCents - savedCents, 0)

  val isMet: Boolean get() = savedCents >= goal.targetCents

  val fill: Double get() = if (goal.targetCents > 0) (maxOf(savedCents, 0).toDouble() / goal.targetCents).coerceIn(0.0, 1.0) else 1.0
}

/**
 * Works out a savings goal's progress and pace from balances the user keeps and the pay schedule, ported from the
 * PC's SavingsPlan. It never says where to put the money, only how much keeps the goal on track.
 */
object SavingsPlan {
  private const val LONGEST_PLAN_DAYS = 800

  /**
   * Words that make a scheduled bill a savings transfer or investing purchase. The PC adds its brokerage profile's
   * name; the phone has no bank profiles, and "brokerage" is already here.
   */
  private val savingWords = Regex("\\b(sav(e|es|ing|ings)|transfer\\w*|invest\\w*|cushion|brokerage|roth|ira|etf|index fund)\\b", setOf(RegexOption.IGNORE_CASE))
  private val investingWords = Regex("\\b(invest\\w*|brokerage|roth|ira|etf|index fund|stocks?|shares)\\b", setOf(RegexOption.IGNORE_CASE))

  /** Money set aside: savings, cushion, and invested accounts. Checking and cards don't count. */
  fun savedBalance(accounts: List<BudgetAccount>): Long = accounts.filter(::isSavings).sumOf { it.balanceCents }

  fun isSavings(account: BudgetAccount): Boolean = account.kind == AccountKind.Savings || account.kind == AccountKind.Cushion || account.kind == AccountKind.Invested

  /** A scheduled item that moves money into savings or investing rather than paying a bill, by its name. */
  fun isTransfer(label: String): Boolean = savingWords.containsMatchIn(label)

  /** A transfer that buys investments, as opposed to one that only moves money into savings. */
  fun isInvesting(label: String): Boolean = investingWords.containsMatchIn(label)

  fun status(goal: SavingsGoal, accounts: List<BudgetAccount>, today: LocalDate, schedule: List<ScheduledItem>, received: List<PayDeposit>? = null): SavingsGoalStatus {
    val saved = savedBalance(accounts) - goal.startCents
    val left = maxOf(goal.targetCents - saved, 0)
    val hasAccount = accounts.any(::isSavings)
    val by = goal.by
    if (by == null || left == 0L) return SavingsGoalStatus(goal, saved, 0, null, null, null, hasAccount)

    val days = (by.toEpochDay() - today.toEpochDay()).coerceIn(0, LONGEST_PLAN_DAYS.toLong()).toInt()
    val flows = if (days > 0) BudgetMath.flows(today, days, schedule, emptyList(), received) else emptyList()
    val paydays = flows.filter { it.cents > 0 }.map { it.date }.distinct()

    if (days == 0) return SavingsGoalStatus(goal, saved, left, null, null, null, hasAccount)

    if (paydays.isNotEmpty()) {
      // The money from this paycheck covers the share due before the next one, less any transfer already scheduled then.
      val next = paydays[0]
      val perPaycheck = ceilingDiv(left, paydays.size)
      val scheduled = flows.filter { it.date < next && it.cents < 0 && isTransfer(it.label) }.sumOf { -it.cents }
      return SavingsGoalStatus(goal, saved, maxOf(perPaycheck - scheduled, 0), perPaycheck, null, next, hasAccount)
    }

    val months = maxOf(((by.year - today.year) * 12) + by.monthValue - today.monthValue, 1)
    val perMonth = ceilingDiv(left, months)
    val thisMonth = flows.filter { it.date.monthValue == today.monthValue && it.date.year == today.year && it.cents < 0 && isTransfer(it.label) }.sumOf { -it.cents }
    return SavingsGoalStatus(goal, saved, maxOf(perMonth - thisMonth, 0), null, perMonth, null, hasAccount)
  }

  /** One or two plain lines about where the goal stands. */
  fun describe(status: SavingsGoalStatus, today: LocalDate): String {
    val goal = status.goal
    val by = goal.by?.let { " by ${BudgetText.short(it)}" } ?: ""
    val headline = "Savings goal: ${BudgetText.money(maxOf(status.savedCents, 0))} of ${BudgetText.money(goal.targetCents)}$by, counting from ${BudgetText.short(goal.setOn)}."
    return "$headline ${pace(status, today)}"
  }

  /** The pace that keeps the goal on track, or that it's met, plus a note when nothing measures it yet. */
  fun pace(status: SavingsGoalStatus, today: LocalDate): String {
    val lines = mutableListOf<String>()
    val end = status.goal.by
    when {
      status.isMet -> lines += "You've reached it."
      end != null && end <= today -> lines += "The date has come, with ${BudgetText.money(status.leftCents)} to go. Pick a new date whenever you like."
      status.perPaycheckCents != null -> lines += "About ${BudgetText.money(status.perPaycheckCents)} a paycheck keeps it on track."
      status.perMonthCents != null -> lines += "About ${BudgetText.money(status.perMonthCents)} a month keeps it on track."
      else -> lines += "${BudgetText.money(status.leftCents)} to go."
    }
    if (!status.hasSavingsAccount) lines += "I don't have a savings or cushion balance to measure it by yet. Set one, such as \"cushion is at \$200\"."
    return lines.joinToString(" ")
  }

  private fun ceilingDiv(cents: Long, parts: Int): Long = (cents + parts - 1) / parts
}
