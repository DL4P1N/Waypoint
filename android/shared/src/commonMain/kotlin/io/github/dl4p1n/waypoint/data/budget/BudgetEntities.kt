package io.github.dl4p1n.waypoint.data.budget

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.dl4p1n.waypoint.data.Synced

/*
 * The budget's tables (sync phase 3, docs/design/sync-design.md 1.9), with the PC's own columns so sync maps them one to one.
 * Teller's tokens and setup never come here: only the data the PC read from the bank does.
 */

/** A purchase from the PC's items of kind Expense, or one added here, with the PC's columns. created_at is local wall time; account is the budget account it was read from, or null when typed. */
@Entity(tableName = "expenses", indices = [Index(value = ["uid"], unique = true)])
data class ExpenseEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val title: String,
  @ColumnInfo(name = "due_date") val dueDate: String? = null,
  @ColumnInfo(name = "amount_cents") val amountCents: Long? = null,
  val category: String? = null,
  @ColumnInfo(name = "one_off") val oneOff: Boolean = false,
  @ColumnInfo(name = "reimbursed_cents") val reimbursedCents: Long = 0,
  @ColumnInfo(name = "import_key") val importKey: String? = null,
  val account: String? = null,
  @ColumnInfo(name = "created_at") val createdAt: String,
  val canceled: Boolean = false,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A spending category and its cap. period is Month or Week, read with the cap. */
@Entity(tableName = "budget_categories", indices = [Index(value = ["uid"], unique = true)])
data class BudgetCategoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  @ColumnInfo(name = "monthly_cents") val monthlyCents: Long? = null,
  val period: String = "Month",
  val position: Int = 0,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** An account and the balance last set for it. kind is Checking, Card, Savings, Cushion or Brokerage, as the PC writes it. */
@Entity(tableName = "budget_accounts", indices = [Index(value = ["uid"], unique = true)])
data class BudgetAccountEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  val kind: String,
  @ColumnInfo(name = "balance_cents") val balanceCents: Long,
  @ColumnInfo(name = "updated_on") val updatedOn: String,
  @ColumnInfo(name = "limit_cents") val limitCents: Long? = null,
  @ColumnInfo(name = "close_day") val closeDay: Int? = null,
  @ColumnInfo(name = "autopay_day") val autopayDay: Int? = null,
  @ColumnInfo(name = "alert_cents") val alertCents: Long? = null,
  @ColumnInfo(name = "set_at") val setAt: String? = null,
  val position: Int = 0,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A store the budget has learned a category for. match is lower case. */
@Entity(tableName = "merchant_rules", indices = [Index(value = ["uid"], unique = true)])
data class MerchantRuleEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val match: String,
  val category: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A purchase waiting a day or two before it's bought. added_at is local wall time. */
@Entity(tableName = "wait_list", indices = [Index(value = ["uid"], unique = true)])
data class WaitEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val description: String,
  @ColumnInfo(name = "price_cents") val priceCents: Long,
  @ColumnInfo(name = "added_at") val addedAt: String,
  val hours: Int = 48,
  val reason: String? = null,
  val decision: String? = null,
  @ColumnInfo(name = "checked_in") val checkedIn: Boolean = false,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** Money that came in besides a paycheck. */
@Entity(tableName = "other_income", indices = [Index(value = ["uid"], unique = true)])
data class OtherIncomeEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "received_on") val receivedOn: String,
  val source: String,
  @ColumnInfo(name = "amount_cents") val amountCents: Long,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A checking row read from the bank, a typed paycheck, or an alert standing in for one. Only the PC reads banks; the phone gets these as data. */
@Entity(tableName = "checking_activity", indices = [Index(value = ["uid"], unique = true)])
data class CheckingActivityEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "import_key") val importKey: String,
  @ColumnInfo(name = "posted_on") val postedOn: String,
  val description: String,
  val cents: Long,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A payment to a card, read from the bank on the PC. */
@Entity(tableName = "card_payments", indices = [Index(value = ["uid"], unique = true)])
data class CardPaymentEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "import_key") val importKey: String,
  val account: String,
  @ColumnInfo(name = "paid_on") val paidOn: String,
  val cents: Long,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A paycheck (a positive amount) or bill (negative) and when it comes. days is "1,15"; pattern a PayPattern name. */
@Entity(tableName = "budget_schedule", indices = [Index(value = ["uid"], unique = true)])
data class ScheduleEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val label: String,
  @ColumnInfo(name = "amount_cents") val amountCents: Long,
  val days: String,
  @ColumnInfo(name = "earlier_on_weekend") val earlierOnWeekend: Boolean = false,
  val pattern: String = "MonthDays",
  val anchor: String? = null,
  val account: String? = null,
  @ColumnInfo(name = "added_on") val addedOn: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A pay date read from a work calendar, for the budget_schedule row schedule_id. */
@Entity(tableName = "pay_calendar", indices = [Index(value = ["uid"], unique = true)])
data class PayCalendarEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "schedule_id") val scheduleId: Long? = null,
  @ColumnInfo(name = "pay_on") val payOn: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A paycheck that came in, by its label and the day it was due. */
@Entity(tableName = "pay_deposits", indices = [Index(value = ["uid"], unique = true)])
data class PayDepositEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val label: String,
  @ColumnInfo(name = "due_on") val dueOn: String,
  @ColumnInfo(name = "received_on") val receivedOn: String,
  val cents: Long,
  @ColumnInfo(name = "typed_key") val typedKey: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A credit score written down. added_at is kept as the PC writes it. */
@Entity(tableName = "credit_scores", indices = [Index(value = ["uid"], unique = true)])
data class CreditScoreEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "on_date") val onDate: String,
  val score: Int,
  val source: String? = null,
  val note: String? = null,
  @ColumnInfo(name = "added_at") val addedAt: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** What was owned and owed on one day, as the PC recorded it. */
@Entity(tableName = "net_worth_snapshots", indices = [Index(value = ["uid"], unique = true)])
data class NetWorthSnapshotEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val day: String,
  @ColumnInfo(name = "assets_cents") val assetsCents: Long,
  @ColumnInfo(name = "owed_cents") val owedCents: Long,
  val parts: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** Money that reached the brokerage account. */
@Entity(tableName = "brokerage_deposits", indices = [Index(value = ["uid"], unique = true)])
data class BrokerageDepositEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "received_on") val receivedOn: String,
  val cents: Long,
  @ColumnInfo(name = "message_id") val messageId: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** An imported row matched to another purchase. item_uid is that purchase's uid (in expenses here, so the uid itself is kept). */
@Entity(tableName = "import_matches", indices = [Index(value = ["uid"], unique = true)])
data class ImportMatchEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "import_key") val importKey: String,
  @ColumnInfo(name = "item_uid") val itemUid: String? = null,
  val typed: Boolean,
  val backfilled: Boolean = false,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/**
 * Payment app money that came in, and what the person said it was (the PC's repayments). import_key is the PC's
 * message_id, made the same way on every device, so the same money read on both asks once. status is pending,
 * repaid, income, moved or matched (paid back before answers were kept this way, on the purchase's own repaid amount);
 * rest is what money left after the shares was. same_money is the money itself, which the same payment read two ways
 * (a checking file here, bank sync on the PC) joins on when it syncs. answer_id is the paid back answer's ID, which
 * its shares carry: only shares with the payment's answer_id count.
 */
@Entity(tableName = "repayments", indices = [Index(value = ["uid"], unique = true), Index(value = ["import_key"], unique = true)])
data class RepaymentEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "import_key") val importKey: String,
  val payer: String,
  val cents: Long,
  val note: String? = null,
  @ColumnInfo(name = "received_on") val receivedOn: String,
  @ColumnInfo(defaultValue = "'pending'") val status: String = "pending",
  val rest: String? = null,
  @ColumnInfo(name = "answer_id") val answerId: String? = null,
  @ColumnInfo(name = "same_money") val sameMoney: String? = null,
  /** The other read of the same money this one took (a checking row for bank sync's, or the other way), which syncs. */
  @ColumnInfo(name = "also_key") val alsoKey: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/**
 * Part of a payment that paid back one purchase. item_uid is that purchase's uid (in expenses here, so the uid itself
 * is kept). answer_id is the answer it belongs to; it counts only while that's its payment's answer_id.
 */
@Entity(tableName = "repayment_shares", indices = [Index(value = ["uid"], unique = true), Index(value = ["repayment_key"])])
data class RepaymentShareEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "repayment_key") val repaymentKey: String,
  @ColumnInfo(name = "item_uid") val itemUid: String? = null,
  val cents: Long,
  @ColumnInfo(name = "answer_id") val answerId: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced
