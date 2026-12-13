package io.github.dl4p1n.waypoint.data.budget

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.budget.AccountRow
import io.github.dl4p1n.waypoint.core.budget.BankProfiles
import io.github.dl4p1n.waypoint.core.budget.BrokerageDepositRow
import io.github.dl4p1n.waypoint.core.budget.BudgetData
import io.github.dl4p1n.waypoint.core.budget.BudgetOps
import io.github.dl4p1n.waypoint.core.budget.BudgetWrite
import io.github.dl4p1n.waypoint.core.budget.CardPaymentRow
import io.github.dl4p1n.waypoint.core.budget.CategoryRow
import io.github.dl4p1n.waypoint.core.budget.CheckingActivityRow
import io.github.dl4p1n.waypoint.core.budget.CreditScoreRow
import io.github.dl4p1n.waypoint.core.budget.ExpenseRow
import io.github.dl4p1n.waypoint.core.budget.ImportMatchRow
import io.github.dl4p1n.waypoint.core.budget.ImportReply
import io.github.dl4p1n.waypoint.core.budget.ImportResult
import io.github.dl4p1n.waypoint.core.budget.StatementImport
import io.github.dl4p1n.waypoint.core.budget.StatementProblem
import io.github.dl4p1n.waypoint.core.budget.MerchantRuleRow
import io.github.dl4p1n.waypoint.core.budget.NetWorthSnapshotRow
import io.github.dl4p1n.waypoint.core.budget.OpReply
import io.github.dl4p1n.waypoint.core.budget.OpResult
import io.github.dl4p1n.waypoint.core.budget.OpenItemRow
import io.github.dl4p1n.waypoint.core.budget.OtherIncomeRow
import io.github.dl4p1n.waypoint.core.budget.PayCalendarRow
import io.github.dl4p1n.waypoint.core.budget.PayDepositRow
import io.github.dl4p1n.waypoint.core.budget.RepaymentRow
import io.github.dl4p1n.waypoint.core.budget.RepaymentShareRow
import io.github.dl4p1n.waypoint.core.budget.ScheduleRow
import io.github.dl4p1n.waypoint.core.budget.WaitRow
import io.github.dl4p1n.waypoint.core.budget.WorkDateRow
import io.github.dl4p1n.waypoint.core.budget.WorkHourRow
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The Budget page's data: everything it reads as one [BudgetData], read again whenever a budget table, a synced
 * setting or the work hours change, and its changes. Each change reads the data, asks [BudgetOps] what to write, and
 * writes it in one transaction as plain Room writes, so the sync triggers log them and fill in uid and changed_at.
 */
class BudgetRepository(
  private val db: WaypointDatabase,
  private val now: Now,
  val zone: ZoneId = ZoneId.systemDefault(),
  /** The bank profiles the PC sent, which change how purchases and balances read. */
  private val profiles: Flow<BankProfiles> = flowOf(BankProfiles.NONE),
) {
  private val dao = db.budget()

  fun now() = now.now()

  /** The budget as it is, again after every change to it or to the bank profiles. */
  fun observe(): Flow<BudgetData> =
    combine(dao.observeChanges(), db.evening().observeWeekly(), profiles) { changes, _, _ -> changes }.conflate().map { snapshot() }

  /** Everything the budget reads, at one moment. */
  suspend fun snapshot(): BudgetData = db.withTransaction {
    val evening = db.evening()
    BudgetData(
      expenses = dao.allExpenses().map { ExpenseRow(it.id, it.title, it.dueDate, it.amountCents, it.category, it.oneOff, it.reimbursedCents, it.importKey, it.account, it.createdAt, it.canceled, it.uid) },
      categories = dao.allCategorys().map { CategoryRow(it.name, it.monthlyCents, it.period, it.position, it.id) },
      accounts = dao.allAccounts().map { AccountRow(it.name, it.kind, it.balanceCents, it.updatedOn, it.limitCents, it.closeDay, it.autopayDay, it.alertCents, it.setAt, it.position, it.id) },
      merchantRules = dao.allMerchantRules().map { MerchantRuleRow(it.match, it.category, it.id) },
      waitList = dao.allWaits().map { WaitRow(it.id, it.description, it.priceCents, it.addedAt, it.hours, it.reason, it.decision, it.checkedIn) },
      otherIncome = dao.allOtherIncomes().map { OtherIncomeRow(it.id, it.receivedOn, it.source, it.amountCents) },
      checkingActivity = dao.allCheckingActivitys().map { CheckingActivityRow(it.importKey, it.postedOn, it.description, it.cents, it.id) },
      cardPayments = dao.allCardPayments().map { CardPaymentRow(it.importKey, it.account, it.paidOn, it.cents, it.id) },
      schedule = dao.allSchedules().map { ScheduleRow(it.id, it.label, it.amountCents, it.days, it.earlierOnWeekend, it.pattern, it.anchor, it.account, it.addedOn) },
      payCalendar = dao.allPayCalendars().mapNotNull { row -> row.scheduleId?.let { PayCalendarRow(it, row.payOn) } },
      payDeposits = dao.allPayDeposits().map { PayDepositRow(it.label, it.dueOn, it.receivedOn, it.cents, it.typedKey) },
      creditScores = dao.allCreditScores().map { CreditScoreRow(it.id, it.onDate, it.score, it.source, it.note, it.addedAt) },
      netWorthSnapshots = dao.allNetWorthSnapshots().map { NetWorthSnapshotRow(it.day, it.assetsCents, it.owedCents, it.parts) },
      brokerageDeposits = dao.allBrokerageDeposits().map { BrokerageDepositRow(it.id, it.receivedOn, it.cents, it.messageId) },
      importMatches = dao.allImportMatchs().mapNotNull { row -> row.itemUid?.let { ImportMatchRow(row.importKey, it, row.typed, row.backfilled) } },
      repayments = dao.allRepayments().map { RepaymentRow(it.importKey, it.payer, it.cents, it.note, it.receivedOn, it.status, it.rest, it.id, it.sameMoney, it.answerId, it.alsoKey) },
      repaymentShares = dao.allRepaymentShares().mapNotNull { row -> row.itemUid?.let { RepaymentShareRow(row.repaymentKey, it, row.cents, row.id, row.answerId) } },
      workHours = evening.weekly().map { WorkHourRow(it.day, it.startTime, it.endTime) },
      workDates = evening.dates().map { WorkDateRow(it.workDate, it.startTime, it.endTime) },
      preferences = dao.preferences().filter { it.uid.startsWith(PREF) }.associate { it.uid.removePrefix(PREF) to it.value },
      // Phone to-dos carry no amount, so none counts as a bill; the forecast reads them the PC's way all the same.
      openItems = evening.openItems(OPEN_KINDS).map { OpenItemRow(it.id, it.title, it.kind, it.dueDate, null, it.recurrence, it.dueTime) },
      // The phone keeps no capture times, so "What's helping" starts from the first purchase written down.
      firstUsedOn = null,
    )
  }

  /**
   * Makes one change: [op] reads the budget as it is now, and what it says to write is written in the same
   * transaction. The reply carries a purchase it added, so the page can offer to take it back.
   */
  suspend fun change(op: BudgetOps.() -> OpResult?): OpReply? = db.withTransaction {
    val at = now.now()
    val result = BudgetOps(snapshot(), at.toLocalDate(), at, zone).op() ?: return@withTransaction null
    var added: Long? = null
    result.writes.forEach { write -> apply(write)?.let { added = it } }
    if (added != null) result.reply.copy(itemId = added) else result.reply
  }

  /** A question that changes nothing, such as "Can I afford this?". */
  suspend fun <T> ask(question: BudgetOps.() -> T): T {
    val at = now.now()
    return BudgetOps(snapshot(), at.toLocalDate(), at, zone).question()
  }

  /**
   * Imports bank files picked on the phone, as the PC's Import card or bank CSV does: each file is read and applied in
   * turn, one that can't be read is said and doesn't stop the others, and the reply is the PC's. [files] holds each
   * file's text, or why it couldn't be opened. All of it is one write, read with the bank profiles the PC sent (or its
   * built-in ones). Call it off the main thread: a large file takes a while to read. [ImportDone.questions] says how
   * many payments from the payment app now wait to be asked about.
   */
  suspend fun importStatements(files: List<StatementFile>): ImportDone {
    val bank = profiles.first()
    return db.withTransaction {
      val at = now.now()
      val data = snapshot()
      val results = mutableListOf<ImportResult>()
      val problems = mutableListOf<String>()
      val writes = BankProfiles.use(bank) {
        val engine = StatementImport(data, at.toLocalDate(), at, zone)
        for (file in files) {
          val text = file.text
          if (text == null) {
            problems += file.problem ?: OPEN_PROBLEM
            continue
          }
          try {
            results += engine.importStatement(text)
          } catch (problem: StatementProblem) {
            problems += problem.message ?: OPEN_PROBLEM
          }
        }
        engine.writes.toList()
      }
      writes.forEach { apply(it) }
      ImportDone(ImportReply.describe(results, problems), results.sumOf { it.questions })
    }
  }

  /** Writes one change. Returns the new purchase's id when it adds one. */
  private suspend fun apply(write: BudgetWrite): Long? {
    when (write) {
      is BudgetWrite.AddExpense ->
        return dao.insertExpense(ExpenseEntity(title = write.title, dueDate = write.dueDate.toString(), amountCents = write.amountCents, category = write.category, createdAt = write.createdAt))
      is BudgetWrite.SetExpenseCategory -> expense(write.id)?.let { dao.updateExpense(it.copy(category = write.category)) }
      is BudgetWrite.CategorizeMatching ->
        dao.allExpenses().filter { it.title.lowercase().contains(write.match) && it.category != write.category }.forEach { dao.updateExpense(it.copy(category = write.category)) }
      is BudgetWrite.SetOneOff -> expense(write.id)?.let { dao.updateExpense(it.copy(oneOff = write.oneOff)) }
      is BudgetWrite.SetReimbursed -> expense(write.id)?.let { dao.updateExpense(it.copy(reimbursedCents = write.cents)) }
      is BudgetWrite.SetCanceled -> expense(write.id)?.let { dao.updateExpense(it.copy(canceled = write.canceled)) }
      is BudgetWrite.SaveCategory -> {
        val categories = dao.allCategorys()
        val existing = categories.firstOrNull { it.name == write.name }
        if (existing == null) {
          dao.insertCategory(BudgetCategoryEntity(name = write.name, monthlyCents = write.monthlyCents, period = write.period.name, position = (categories.maxOfOrNull { it.position } ?: 0) + 1))
        } else {
          dao.updateCategory(existing.copy(monthlyCents = write.monthlyCents, period = write.period.name))
        }
      }
      is BudgetWrite.MoveCategory -> moveCategory(write.from, write.to)
      is BudgetWrite.SaveAccount -> {
        val row = write.account
        val accounts = dao.allAccounts()
        val existing = accounts.firstOrNull { it.name == row.name }
        val entity = BudgetAccountEntity(
          name = row.name, kind = row.kind, balanceCents = row.balanceCents, updatedOn = row.updatedOn, limitCents = row.limitCents, closeDay = row.closeDay,
          autopayDay = row.autopayDay, alertCents = row.alertCents, setAt = row.setAt, position = (accounts.maxOfOrNull { it.position } ?: 0) + 1,
        )
        if (existing == null) dao.insertAccount(entity) else dao.updateAccount(entity.copy(id = existing.id, position = existing.position, uid = existing.uid, changedAt = existing.changedAt))
      }
      is BudgetWrite.SaveMerchantRule -> {
        val existing = dao.allMerchantRules().firstOrNull { it.match == write.match }
        if (existing == null) dao.insertMerchantRule(MerchantRuleEntity(match = write.match, category = write.category)) else dao.updateMerchantRule(existing.copy(category = write.category))
      }
      is BudgetWrite.AddWait -> dao.insertWait(WaitEntity(description = write.description, priceCents = write.priceCents, addedAt = write.addedAt, hours = write.hours, reason = write.reason))
      is BudgetWrite.SetWaitDecision -> dao.allWaits().firstOrNull { it.id == write.id }?.let { dao.updateWait(it.copy(decision = write.decision)) }
      is BudgetWrite.AddIncome -> dao.insertOtherIncome(OtherIncomeEntity(receivedOn = write.receivedOn.toString(), source = write.source, amountCents = write.amountCents))
      is BudgetWrite.SetPreference -> setPreference(write.key, write.value)
      is BudgetWrite.AddSchedule -> write.row.let {
        dao.insertSchedule(ScheduleEntity(label = it.label, amountCents = it.amountCents, days = it.days, earlierOnWeekend = it.earlierOnWeekend, pattern = it.pattern, anchor = it.anchor, account = it.account, addedOn = it.addedOn))
      }
      is BudgetWrite.UpdatePaycheck -> schedule(write.id)?.let {
        dao.updateSchedule(it.copy(amountCents = write.amountCents, days = write.days, pattern = write.pattern.name, anchor = write.anchor?.toString()))
      }
      is BudgetWrite.UpdateBill -> schedule(write.id)?.let {
        dao.updateSchedule(it.copy(amountCents = write.amountCents, days = write.days, pattern = write.pattern.name, anchor = write.anchor?.toString(), account = write.account))
      }
      is BudgetWrite.DeleteBill -> schedule(write.id)?.takeIf { it.amountCents < 0 }?.let { dao.deleteSchedule(it) }
      is BudgetWrite.ClearPayCalendar -> dao.allPayCalendars().filter { it.scheduleId == write.scheduleId }.forEach { dao.deletePayCalendar(it) }
      is BudgetWrite.AddCheckingActivity -> write.row.let { row ->
        if (dao.checkingByKey(row.importKey).isEmpty()) {
          dao.insertCheckingActivity(CheckingActivityEntity(importKey = row.importKey, postedOn = row.postedOn, description = row.description, cents = row.cents))
        }
      }
      is BudgetWrite.DeleteCheckingActivity -> dao.checkingByKey(write.importKey).forEach { dao.deleteCheckingActivity(it) }
      is BudgetWrite.ImportExpense -> write.row.let { row ->
        dao.insertExpense(
          ExpenseEntity(
            title = row.title, dueDate = row.dueDate, amountCents = row.amountCents, category = row.category, importKey = row.importKey,
            account = row.account, createdAt = row.createdAt, uid = row.uid,
          )
        )
      }
      is BudgetWrite.AddImportMatch -> write.row.let { row ->
        if (dao.importMatchCount(row.importKey) == 0) dao.insertImportMatch(ImportMatchEntity(importKey = row.importKey, itemUid = row.itemUid, typed = row.typed, backfilled = row.backfilled))
      }
      is BudgetWrite.AddCardPayment -> write.row.let { row ->
        if (dao.cardPaymentCount(row.importKey) == 0) dao.insertCardPayment(CardPaymentEntity(importKey = row.importKey, account = row.account, paidOn = row.paidOn, cents = row.cents))
      }
      is BudgetWrite.RecordDeposit -> write.row.let { row ->
        val existing = dao.allPayDeposits().firstOrNull { it.label == row.label && it.dueOn == row.dueOn }
        if (existing == null) {
          dao.insertPayDeposit(PayDepositEntity(label = row.label, dueOn = row.dueOn, receivedOn = row.receivedOn, cents = row.cents, typedKey = row.typedKey))
        } else {
          dao.updatePayDeposit(existing.copy(receivedOn = row.receivedOn, cents = row.cents, typedKey = row.typedKey))
        }
      }
      is BudgetWrite.AddRepayment -> write.row.let { row ->
        if (dao.repaymentByKey(row.importKey) == null) {
          dao.insertRepayment(RepaymentEntity(importKey = row.importKey, payer = row.payer, cents = row.cents, note = row.note, receivedOn = row.receivedOn, status = row.status, rest = row.rest,
            sameMoney = row.sameMoney, answerId = row.answerId, alsoKey = row.alsoKey))
        }
      }
      is BudgetWrite.SetRepaymentAlsoKey -> dao.repaymentByKey(write.repaymentKey)?.let { dao.updateRepayment(it.copy(alsoKey = write.alsoKey)) }
      is BudgetWrite.AddRepaymentShare -> {
        val existing = dao.sharesOfAnswer(write.answerId).firstOrNull { it.itemUid == write.itemUid }
        if (existing == null) dao.insertRepaymentShare(RepaymentShareEntity(repaymentKey = write.repaymentKey, itemUid = write.itemUid, cents = write.cents, answerId = write.answerId))
        else dao.updateRepaymentShare(existing.copy(cents = existing.cents + write.cents))
      }
      is BudgetWrite.SetRepaymentAnswer -> dao.repaymentByKey(write.repaymentKey)?.let { dao.updateRepayment(it.copy(status = write.status, rest = write.rest, answerId = write.answerId)) }
      is BudgetWrite.DeleteRepaymentShares -> dao.sharesOf(write.repaymentKey, write.answerId).forEach { dao.deleteRepaymentShare(it) }
      is BudgetWrite.AddCreditScore ->
        dao.insertCreditScore(CreditScoreEntity(onDate = write.onDate.toString(), score = write.score, source = write.source, note = write.note, addedAt = write.addedAt))
    }
    return null
  }

  /**
   * The PC's MoveCategory: purchases and merchant rules move to [to]. If [to] is already a category, the two merge
   * and its own cap wins; otherwise the category is renamed.
   */
  private suspend fun moveCategory(from: String, to: String) {
    dao.allExpenses().filter { it.category != null && it.category.lowercase() == from.lowercase() && it.category != to }.forEach { dao.updateExpense(it.copy(category = to)) }
    dao.allMerchantRules().filter { it.category.lowercase() == from.lowercase() && it.category != to }.forEach { dao.updateMerchantRule(it.copy(category = to)) }
    val categories = dao.allCategorys()
    val source = categories.firstOrNull { it.name == from }
    val target = categories.firstOrNull { it.name == to }
    when {
      source == null -> Unit
      target == null -> dao.updateCategory(source.copy(name = to))
      from != to -> {
        if (target.monthlyCents == null && source.monthlyCents != null) dao.updateCategory(target.copy(monthlyCents = source.monthlyCents))
        dao.deleteCategory(source)
      }
    }
  }

  /** A synced setting, by its uid pref:<key>: changed if it's there, added if not. */
  private suspend fun setPreference(key: String, value: String) {
    val evening = db.evening()
    val uid = PreferenceEntity.uidFor(key)
    val existing = evening.preference(uid)
    if (existing == null) evening.insertPreference(PreferenceEntity(value = value, uid = uid)) else if (existing.value != value) evening.updatePreference(existing.copy(value = value))
  }

  private suspend fun expense(id: Long): ExpenseEntity? = dao.allExpenses().firstOrNull { it.id == id }

  private suspend fun schedule(id: Long): ScheduleEntity? = dao.allSchedules().firstOrNull { it.id == id }

  /** What importing bank files said, and how many payments it brought to ask about. */
  data class ImportDone(val reply: String, val questions: Int)

  /** A bank file the user picked: its text, or why it couldn't be opened. */
  data class StatementFile(val text: String?, val problem: String? = null)

  private companion object {
    const val PREF = "pref:"

    /** Said for a file that couldn't be opened, when nothing better is known. */
    const val OPEN_PROBLEM = "That file couldn't be opened."

    /** The PC's items To do lists as open, for the forecast. Purchases and shopping aren't to-dos. */
    val OPEN_KINDS = listOf("Task", "Reminder", "Deadline", "Exam", "Event")
  }
}
