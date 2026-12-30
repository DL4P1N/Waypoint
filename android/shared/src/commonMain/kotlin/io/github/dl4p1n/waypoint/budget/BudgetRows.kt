package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.DayOfWeek

/*
 * The budget's rows as the phone keeps them, one class per table, with the PC's column names in camelCase
 * (src/Waypoint.Core/Data/WaypointDatabase.Schema.cs). Dates are "yyyy-MM-dd" text and moments local wall time, as
 * both databases keep them, so the math reads them exactly as the PC's SQL does. The Room entities in data/budget are
 * turned into these, so the math runs the same in the JVM tests.
 */

/** A purchase: the PC's items row of kind Expense, as the phone's expenses table keeps it. */
data class ExpenseRow(
  val id: Long,
  val title: String,
  val dueDate: String?,
  val amountCents: Long?,
  val category: String? = null,
  val oneOff: Boolean = false,
  val reimbursedCents: Long = 0,
  val importKey: String? = null,
  /** The budget account it was read from (the PC's capture text after "Imported: "), or null when typed. */
  val account: String? = null,
  /** When it was written down, local wall time "yyyy-MM-ddTHH:mm:ss" (the PC's capture created_at). */
  val createdAt: String,
  val canceled: Boolean = false,
  val uid: String = "",
)

data class CategoryRow(val name: String, val monthlyCents: Long?, val period: String = "Month", val position: Int = 0, val id: Long = 0)

data class AccountRow(
  val name: String,
  val kind: String,
  val balanceCents: Long,
  val updatedOn: String,
  val limitCents: Long? = null,
  val closeDay: Int? = null,
  val autopayDay: Int? = null,
  val alertCents: Long? = null,
  /** The moment the balance was typed, as the PC writes a DateTimeOffset ("2026-12-08T09:15:00.0000000-06:00"). */
  val setAt: String? = null,
  val position: Int = 0,
  val id: Long = 0,
)

data class MerchantRuleRow(val match: String, val category: String, val id: Long = 0)

data class WaitRow(
  val id: Long,
  val description: String,
  val priceCents: Long,
  /** Local wall time "yyyy-MM-ddTHH:mm:ss". */
  val addedAt: String,
  val hours: Int = 48,
  val reason: String? = null,
  val decision: String? = null,
  /** Whether some device already said the wait is over. It syncs, so only one does. */
  val checkedIn: Boolean = false,
  val uid: String = "",
)

data class OtherIncomeRow(val id: Long, val receivedOn: String, val source: String, val amountCents: Long)

data class CheckingActivityRow(val importKey: String, val postedOn: String, val description: String, val cents: Long, val id: Long = 0)

data class CardPaymentRow(val importKey: String, val account: String, val paidOn: String, val cents: Long, val id: Long = 0)

/** A paycheck (positive) or bill (negative) on the budget schedule. days is "1,15"; pattern a PayPattern name. */
data class ScheduleRow(
  val id: Long,
  val label: String,
  val amountCents: Long,
  val days: String,
  val earlierOnWeekend: Boolean = false,
  val pattern: String = "MonthDays",
  val anchor: String? = null,
  val account: String? = null,
  val addedOn: String? = null,
)

/** A pay date read from a work calendar, for the schedule row [scheduleId]. */
data class PayCalendarRow(val scheduleId: Long, val payOn: String)

data class PayDepositRow(val label: String, val dueOn: String, val receivedOn: String, val cents: Long, val typedKey: String? = null)

data class CreditScoreRow(val id: Long, val onDate: String, val score: Int, val source: String? = null, val note: String? = null, val addedAt: String)

data class NetWorthSnapshotRow(val day: String, val assetsCents: Long, val owedCents: Long, val parts: String)

data class BrokerageDepositRow(val id: Long, val receivedOn: String, val cents: Long, val messageId: String? = null)

/** An imported row matched to another purchase. [itemUid] is the purchase it matched (an ExpenseRow's uid). */
data class ImportMatchRow(val importKey: String, val itemUid: String, val typed: Boolean, val backfilled: Boolean = false)

/**
 * Payment app money that came in, and what it was (the PC's repayments). [importKey] is the PC's message_id, made the
 * same way on every device. [status] is pending, repaid, income, moved or matched; [rest] what money left after the
 * shares was. [sameMoney] is the money itself, which the same payment read two ways joins on when it syncs, and
 * [answerId] the paid back answer's ID, which its shares carry. [alsoKey] is the other read of the same money this one
 * took (a checking row for a bank sync one, or the other way), so a second like payment is never taken as it.
 */
data class RepaymentRow(
  val importKey: String,
  val payer: String,
  val cents: Long,
  val note: String?,
  val receivedOn: String,
  val status: String = PaymentAppAnswers.WAITING,
  val rest: String? = null,
  val id: Long = 0,
  val sameMoney: String? = null,
  val answerId: String? = null,
  val alsoKey: String? = null,
)

/**
 * Part of a payment that paid back one purchase. [itemUid] is the purchase's uid (an ExpenseRow's). [answerId] is the
 * answer it belongs to; it counts only while that's its payment's answer, and null never does.
 */
data class RepaymentShareRow(val repaymentKey: String, val itemUid: String, val cents: Long, val id: Long = 0, val answerId: String? = null)

/** A weekly shift: day is a DayOfWeek name as the PC writes it ("Monday"), times "HH:mm". */
data class WorkHourRow(val day: String, val startTime: String, val endTime: String)

/** A timed work shift from a calendar set to Usually Work shift: the calendar's name, and UTC instants. */
data class WorkCalendarRow(val calendar: String, val startAt: String, val endAt: String)

/** A shift on one date, overriding that weekday's usual hours. Null times mean no work that day. */
data class WorkDateRow(val workDate: String, val startTime: String?, val endTime: String?)

/**
 * An open to-do as To do lists it (the PC's items row with done = 0), for the forecast: one that repeats and carries
 * an amount counts as a bill on its next date (GetForecastSchedule). kind is the PC's ItemKind name ("Task"),
 * recurrence the PC's text ("Month/1/") or null, dueTime "HH:mm" or null.
 */
data class OpenItemRow(
  val id: Long,
  val title: String,
  val kind: String,
  val dueDate: String?,
  val amountCents: Long?,
  val recurrence: String?,
  val dueTime: String? = null,
  /** The date it usually comes on, "yyyy-MM-dd", when it was moved off it: its repeats count on from there. */
  val usualDate: String? = null,
)

/**
 * Everything the budget reads, at one moment. [workHours] and [workDates] are the PC's work tables, which pay
 * estimates read shifts from (GetShifts). [preferences] holds the synced keys by name (monthly_budget_cents,
 * savings_goal_cents, savings_goal_by, savings_goal_set_on, savings_goal_start_cents, wait_hours, hourly_rate, the four of [MoneyNumber],
 * work_commute_minutes), the same text values the PC keeps.
 *
 * Two more than the budget tables, since the PC's page reads them too: [openItems], the open to-dos the forecast
 * counts as bills when they repeat with an amount, and [firstUsedOn], the day of the very first capture ("yyyy-MM-dd",
 * the PC's MIN(created_at) over captures), which "What's helping" starts from. Null takes the first purchase's day.
 */
data class BudgetData(
  val expenses: List<ExpenseRow> = emptyList(),
  val categories: List<CategoryRow> = emptyList(),
  val accounts: List<AccountRow> = emptyList(),
  val merchantRules: List<MerchantRuleRow> = emptyList(),
  val waitList: List<WaitRow> = emptyList(),
  val otherIncome: List<OtherIncomeRow> = emptyList(),
  val checkingActivity: List<CheckingActivityRow> = emptyList(),
  val cardPayments: List<CardPaymentRow> = emptyList(),
  val schedule: List<ScheduleRow> = emptyList(),
  val payCalendar: List<PayCalendarRow> = emptyList(),
  val payDeposits: List<PayDepositRow> = emptyList(),
  val creditScores: List<CreditScoreRow> = emptyList(),
  val netWorthSnapshots: List<NetWorthSnapshotRow> = emptyList(),
  val brokerageDeposits: List<BrokerageDepositRow> = emptyList(),
  val importMatches: List<ImportMatchRow> = emptyList(),
  val repayments: List<RepaymentRow> = emptyList(),
  val repaymentShares: List<RepaymentShareRow> = emptyList(),
  val workHours: List<WorkHourRow> = emptyList(),
  val workDates: List<WorkDateRow> = emptyList(),
  val workCalendar: List<WorkCalendarRow> = emptyList(),
  val preferences: Map<String, String> = emptyMap(),
  val openItems: List<OpenItemRow> = emptyList(),
  val firstUsedOn: String? = null,
)
