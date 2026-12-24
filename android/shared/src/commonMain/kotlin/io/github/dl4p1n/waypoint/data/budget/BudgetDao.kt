package io.github.dl4p1n.waypoint.data.budget

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import kotlinx.coroutines.flow.Flow

/** The budget tables' reads and writes. BudgetStore is the only caller. */
@Dao
interface BudgetDao {
  /** Moves whenever any budget table, or a synced setting, changes, so the page reads again. */
  @Query(
    "SELECT COUNT(*) || '|' || COALESCE(MAX(changed_at), '') FROM (SELECT changed_at FROM expenses UNION ALL SELECT changed_at FROM budget_categories UNION ALL SELECT changed_at FROM budget_accounts UNION ALL SELECT changed_at FROM merchant_rules UNION ALL SELECT changed_at FROM wait_list UNION ALL SELECT changed_at FROM other_income UNION ALL SELECT changed_at FROM checking_activity UNION ALL SELECT changed_at FROM card_payments UNION ALL SELECT changed_at FROM budget_schedule UNION ALL SELECT changed_at FROM pay_calendar UNION ALL SELECT changed_at FROM pay_deposits UNION ALL SELECT changed_at FROM credit_scores UNION ALL SELECT changed_at FROM net_worth_snapshots UNION ALL SELECT changed_at FROM brokerage_deposits UNION ALL SELECT changed_at FROM import_matches UNION ALL SELECT changed_at FROM repayments UNION ALL SELECT changed_at FROM repayment_shares UNION ALL SELECT changed_at FROM preferences)"
  )
  fun observeChanges(): Flow<String>

  @Query("SELECT * FROM preferences") suspend fun preferences(): List<PreferenceEntity>

  @Query("SELECT * FROM expenses ORDER BY id") suspend fun allExpenses(): List<ExpenseEntity>

  @Insert suspend fun insertExpense(row: ExpenseEntity): Long

  @Update suspend fun updateExpense(row: ExpenseEntity)

  @Delete suspend fun deleteExpense(row: ExpenseEntity)

  @Query("SELECT * FROM budget_categories ORDER BY id") suspend fun allCategorys(): List<BudgetCategoryEntity>

  @Insert suspend fun insertCategory(row: BudgetCategoryEntity): Long

  @Update suspend fun updateCategory(row: BudgetCategoryEntity)

  @Delete suspend fun deleteCategory(row: BudgetCategoryEntity)

  @Query("SELECT * FROM budget_accounts ORDER BY id") suspend fun allAccounts(): List<BudgetAccountEntity>

  @Insert suspend fun insertAccount(row: BudgetAccountEntity): Long

  @Update suspend fun updateAccount(row: BudgetAccountEntity)

  @Delete suspend fun deleteAccount(row: BudgetAccountEntity)

  @Query("SELECT * FROM merchant_rules ORDER BY id") suspend fun allMerchantRules(): List<MerchantRuleEntity>

  @Insert suspend fun insertMerchantRule(row: MerchantRuleEntity): Long

  @Update suspend fun updateMerchantRule(row: MerchantRuleEntity)

  @Delete suspend fun deleteMerchantRule(row: MerchantRuleEntity)

  @Query("SELECT * FROM wait_list ORDER BY id") suspend fun allWaits(): List<WaitEntity>

  @Insert suspend fun insertWait(row: WaitEntity): Long

  @Update suspend fun updateWait(row: WaitEntity)

  @Delete suspend fun deleteWait(row: WaitEntity)

  @Query("SELECT * FROM other_income ORDER BY id") suspend fun allOtherIncomes(): List<OtherIncomeEntity>

  @Insert suspend fun insertOtherIncome(row: OtherIncomeEntity): Long

  @Update suspend fun updateOtherIncome(row: OtherIncomeEntity)

  @Delete suspend fun deleteOtherIncome(row: OtherIncomeEntity)

  @Query("SELECT * FROM checking_activity ORDER BY id") suspend fun allCheckingActivitys(): List<CheckingActivityEntity>

  @Query("SELECT * FROM checking_activity WHERE import_key = :key") suspend fun checkingByKey(key: String): List<CheckingActivityEntity>

  @Query("SELECT COUNT(*) FROM card_payments WHERE import_key = :key") suspend fun cardPaymentCount(key: String): Int

  @Query("SELECT COUNT(*) FROM import_matches WHERE import_key = :key") suspend fun importMatchCount(key: String): Int

  @Insert suspend fun insertCheckingActivity(row: CheckingActivityEntity): Long

  @Update suspend fun updateCheckingActivity(row: CheckingActivityEntity)

  @Delete suspend fun deleteCheckingActivity(row: CheckingActivityEntity)

  @Query("SELECT * FROM card_payments ORDER BY id") suspend fun allCardPayments(): List<CardPaymentEntity>

  @Insert suspend fun insertCardPayment(row: CardPaymentEntity): Long

  @Update suspend fun updateCardPayment(row: CardPaymentEntity)

  @Delete suspend fun deleteCardPayment(row: CardPaymentEntity)

  @Query("SELECT * FROM budget_schedule ORDER BY id") suspend fun allSchedules(): List<ScheduleEntity>

  @Insert suspend fun insertSchedule(row: ScheduleEntity): Long

  @Update suspend fun updateSchedule(row: ScheduleEntity)

  @Delete suspend fun deleteSchedule(row: ScheduleEntity)

  @Query("SELECT * FROM pay_calendar ORDER BY id") suspend fun allPayCalendars(): List<PayCalendarEntity>

  @Insert suspend fun insertPayCalendar(row: PayCalendarEntity): Long

  @Update suspend fun updatePayCalendar(row: PayCalendarEntity)

  @Delete suspend fun deletePayCalendar(row: PayCalendarEntity)

  @Query("SELECT * FROM pay_deposits ORDER BY id") suspend fun allPayDeposits(): List<PayDepositEntity>

  @Insert suspend fun insertPayDeposit(row: PayDepositEntity): Long

  @Update suspend fun updatePayDeposit(row: PayDepositEntity)

  @Delete suspend fun deletePayDeposit(row: PayDepositEntity)

  @Query("SELECT * FROM credit_scores ORDER BY id") suspend fun allCreditScores(): List<CreditScoreEntity>

  @Insert suspend fun insertCreditScore(row: CreditScoreEntity): Long

  @Update suspend fun updateCreditScore(row: CreditScoreEntity)

  @Delete suspend fun deleteCreditScore(row: CreditScoreEntity)

  @Query("SELECT * FROM net_worth_snapshots ORDER BY id") suspend fun allNetWorthSnapshots(): List<NetWorthSnapshotEntity>

  @Insert suspend fun insertNetWorthSnapshot(row: NetWorthSnapshotEntity): Long

  @Update suspend fun updateNetWorthSnapshot(row: NetWorthSnapshotEntity)

  @Delete suspend fun deleteNetWorthSnapshot(row: NetWorthSnapshotEntity)

  @Query("SELECT * FROM brokerage_deposits ORDER BY id") suspend fun allBrokerageDeposits(): List<BrokerageDepositEntity>

  @Insert suspend fun insertBrokerageDeposit(row: BrokerageDepositEntity): Long

  @Update suspend fun updateBrokerageDeposit(row: BrokerageDepositEntity)

  @Delete suspend fun deleteBrokerageDeposit(row: BrokerageDepositEntity)

  @Query("SELECT * FROM import_matches ORDER BY id") suspend fun allImportMatchs(): List<ImportMatchEntity>

  @Insert suspend fun insertImportMatch(row: ImportMatchEntity): Long

  @Update suspend fun updateImportMatch(row: ImportMatchEntity)

  @Delete suspend fun deleteImportMatch(row: ImportMatchEntity)

  @Query("SELECT * FROM repayments ORDER BY id") suspend fun allRepayments(): List<RepaymentEntity>

  @Query("SELECT * FROM repayments WHERE import_key = :key") suspend fun repaymentByKey(key: String): RepaymentEntity?

  @Insert suspend fun insertRepayment(row: RepaymentEntity): Long

  @Update suspend fun updateRepayment(row: RepaymentEntity)

  @Query("SELECT * FROM repayment_shares ORDER BY id") suspend fun allRepaymentShares(): List<RepaymentShareEntity>

  /** A payment's shares: the ones made with its key, and its answer's, which after a join can carry the other key. */
  @Query("SELECT * FROM repayment_shares WHERE repayment_key = :key OR answer_id = :answerId ORDER BY id")
  suspend fun sharesOf(key: String, answerId: String?): List<RepaymentShareEntity>

  @Query("SELECT * FROM repayment_shares WHERE answer_id = :answerId ORDER BY id") suspend fun sharesOfAnswer(answerId: String): List<RepaymentShareEntity>

  @Insert suspend fun insertRepaymentShare(row: RepaymentShareEntity): Long

  @Update suspend fun updateRepaymentShare(row: RepaymentShareEntity)

  @Delete suspend fun deleteRepaymentShare(row: RepaymentShareEntity)

  /**
   * What sync holds of each item's money: the values the PC keeps that the phone's items have no column for, such
   * as a to-do's amount, kept as JSON to send back unchanged (sync_fields.held).
   */
  @Query("SELECT uid, held FROM sync_fields WHERE table_name = 'items' AND grp = 'money' AND held IS NOT NULL")
  suspend fun heldItemMoney(): List<HeldValuesRow>
}

/** One record's held values for a group, as JSON by field name. */
data class HeldValuesRow(val uid: String, val held: String)
