package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.plusHours
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/*
 * The budget's models, ported from the PC (src/Waypoint.Core/Budget/BudgetModels.cs) with the same names, so the
 * phone's Budget page reads the same figures the PC's does.
 */

enum class AccountKind { Checking, Savings, Card, Cushion, Invested }

/** Whether a category is watched week by week or only over the whole month. */
enum class BudgetPeriod { Month, Week }

/** A spending category. MonthlyCents is null if it's tracked but has no cap. A weekly one gets its week cap from it. */
data class BudgetCategory(val name: String, val monthlyCents: Long?, val period: BudgetPeriod = BudgetPeriod.Month)

/**
 * A balance the user keeps up to date. Limit, close day, and autopay day are only for cards. SetAt is the moment a
 * balance was typed, when it was typed for that day, or null for one from before it was kept. AutopayOwedOn is the
 * day of a card's autopay that fell today or in the last few days and that no bank has shown paid ([DueNow]), so the
 * forecast still takes it out of checking. It's worked out each time and never kept.
 */
data class BudgetAccount(
  val name: String,
  val kind: AccountKind,
  val balanceCents: Long,
  val updatedOn: LocalDate,
  val limitCents: Long? = null,
  val closeDay: Int? = null,
  val autopayDay: Int? = null,
  val alertCents: Long? = null,
  val setAt: Instant? = null,
  val autopayOwedOn: LocalDate? = null,
) {
  companion object {
    /**
     * The accounts a name could mean (the PC's BudgetAccount.Named): the one it's the whole name of (case ignored), as
     * a pick in a form always is, or else every one whose name holds it. So Savings is never Vacation Savings.
     */
    fun <T> named(accounts: List<T>, name: String, nameOf: (T) -> String): List<T> {
      val wanted = name.trim()
      val whole = accounts.firstOrNull { nameOf(it).trim().equals(wanted, ignoreCase = true) }
      return if (whole != null) listOf(whole) else accounts.filter { nameOf(it).contains(wanted, ignoreCase = true) }
    }
  }
}

/** How a scheduled item comes around. MonthDays covers both monthly and twice a month. */
enum class PayPattern { MonthDays, Weekly, Biweekly, Once }

/**
 * Money that moves on a schedule. Days are for MonthDays, and Anchor is any one date for Weekly and Biweekly, or the
 * date for Once. Paydays land earlier when the day is on a weekend or bank holiday. Dates are exact ones from a pay
 * calendar, or the days a repeating to-do comes on, which win over the pattern for the span they cover. A bill has a negative amount. Account is the card
 * it's charged to, or null when it comes out of checking. Amounts are estimates for particular dates.
 */
data class ScheduledItem(
  val label: String,
  val amountCents: Long,
  val days: List<Int>,
  val earlierOnWeekend: Boolean = false,
  val pattern: PayPattern = PayPattern.MonthDays,
  val anchor: LocalDate? = null,
  val id: Long = 0,
  val dates: List<LocalDate>? = null,
  val account: String? = null,
  val amounts: Map<LocalDate, Long>? = null,
  /** Dates of a transfer already seen leaving checking ahead of time, which the forecast leaves out. */
  val sent: Set<LocalDate>? = null,
  /** Dates up to today when a bill fell due and no bank has shown it paid ([DueNow]), which the forecast counts as still to come out today. */
  val owed: Set<LocalDate>? = null,
) {
  val isBill: Boolean get() = amountCents < 0

  fun amountOn(day: LocalDate): Long = amounts?.get(day) ?: amountCents
}

/**
 * The main paycheck as the pay schedule form starts out. Pattern is the form's choice ("weekly", "biweekly",
 * "twice_monthly", "monthly"), or null when none fits. HourlyRate is set when paychecks are estimated from shifts, and
 * CalendarThrough when a pay calendar sets the dates.
 */
data class PayScheduleForm(val pattern: String?, val days: List<Int>, val next: LocalDate?, val cents: Long, val hourlyRate: Decimal?, val calendarThrough: LocalDate?)

/** An expected deposit that really arrived. DueOn is the date it was expected, as it lands. */
data class PayDeposit(val label: String, val dueOn: LocalDate, val receivedOn: LocalDate, val cents: Long, val typed: Boolean)

/**
 * One movement of money the forecast expects. Once is set for a one-off, which is never a payday. DueOn is the day a
 * bill or autopay counted today fell due: today, or a day or two back.
 */
data class CashFlow(val date: LocalDate, val label: String, val cents: Long, val isCard: Boolean = false, val once: Boolean = false, val dueOn: LocalDate? = null)

/**
 * What happens between now and the next expected paycheck: the next income that repeats, since a one-off deposit is
 * money in on its day and nothing more. Payday is null if none is scheduled.
 */
data class PaydayOutlook(val payday: CashFlow?, val lowestCents: Long, val lowestOn: LocalDate, val bills: List<CashFlow>)

/** One expense as it counts against the budget. Uid is the purchase's own uid on the phone, to act on it. */
data class SpendingRow(
  val date: LocalDate,
  val title: String,
  val amountCents: Long,
  val category: String,
  val oneOff: Boolean,
  val reimbursedCents: Long,
  val source: String = TYPED_SOURCE,
  val at: LocalTime? = null,
  val id: Long = 0,
  val uid: String = "",
) {
  val netCents: Long get() = amountCents - reimbursedCents

  companion object {
    const val TYPED_SOURCE = "Typed"

    /** Starts the PC's capture text of a purchase read from a bank or card, followed by the account. */
    const val IMPORTED_PREFIX = "Imported: "
  }
}

/** A non-essential purchase waiting out its cooling-off time. */
data class WaitItem(val description: String, val priceCents: Long, val addedAt: LocalDateTime, val hours: Int = BudgetMath.WAIT_HOURS, val reason: String? = null, val id: Long = 0) {
  val readyAt: LocalDateTime get() = addedAt.plusHours(minOf(hours, BudgetMath.MAX_WAIT_HOURS).toLong())
}

/** A purchase taken off the wait list, with what was decided: bought, skipped, or just decided. */
data class SettledWait(val description: String, val priceCents: Long, val addedAt: LocalDateTime, val decision: String)

/** Money from something other than the main paycheck. */
data class OtherIncome(val date: LocalDate, val source: String, val amountCents: Long)

data class ForecastResult(val lowestCents: Long, val lowestOn: LocalDate, val endCents: Long, val endOn: LocalDate)

/** One category's month, with its purchases. The week cap is only there for weekly categories, in the current month. */
data class CategoryDetail(
  val name: String,
  val capCents: Long?,
  val monthCents: Long,
  val weekCapCents: Long?,
  val weekCents: Long?,
  val rows: List<SpendingRow>,
  val period: BudgetPeriod = BudgetPeriod.Month,
) {
  val isOver: Boolean get() = (capCents != null && monthCents > capCents) || (weekCapCents != null && weekCents != null && weekCents > weekCapCents)
}

/** One line of a report. Note is how a flagged row reads in a short list of what's worth a look. */
data class ReportRow(val label: String, val value: String, val flagged: Boolean = false, val note: String? = null)

data class ReportSection(val title: String, val rows: List<ReportRow>)

/** The day's figures behind Briefing.SafeToSpendToday and its reason. */
object Briefing {
  /** What's left in the month, spread over the days remaining. Never below zero. */
  fun safeToSpendToday(monthlyCents: Long, spentBeforeToday: Long, spentToday: Long, today: LocalDate): Long =
    maxOf(todaysShare(monthlyCents, spentBeforeToday, today) - spentToday, 0)

  /** Why there's nothing left to spend today, so a bare $0.00 isn't a puzzle. Null while there's room. */
  fun safeToSpendReason(monthlyCents: Long, spentBeforeToday: Long, spentToday: Long, today: LocalDate): String? {
    if (safeToSpendToday(monthlyCents, spentBeforeToday, spentToday, today) > 0) return null
    val share = todaysShare(monthlyCents, spentBeforeToday, today)
    return if (share <= 0) {
      "This month's ${money(monthlyCents)} budget is used up."
    } else {
      "${money(spentToday)} spent today, more than today's ${money(share)} share of the month."
    }
  }

  /** What's left in the month, split evenly over the days remaining, today included. */
  private fun todaysShare(monthlyCents: Long, spentBeforeToday: Long, today: LocalDate): Long {
    val daysLeft = today.lengthOfMonth() - today.day + 1
    return (monthlyCents - spentBeforeToday) / daysLeft
  }

  /** "$1,234.56". */
  fun money(cents: Long): String = BudgetText.money(cents)
}
