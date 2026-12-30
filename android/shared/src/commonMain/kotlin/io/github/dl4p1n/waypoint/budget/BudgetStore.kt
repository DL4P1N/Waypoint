package io.github.dl4p1n.waypoint.budget

import androidx.room.deferredTransaction
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.Want
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.budget.BudgetAccountEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetCategoryEntity
import io.github.dl4p1n.waypoint.data.budget.CardPaymentEntity
import io.github.dl4p1n.waypoint.data.budget.CheckingActivityEntity
import io.github.dl4p1n.waypoint.data.budget.CreditScoreEntity
import io.github.dl4p1n.waypoint.data.budget.ExpenseEntity
import io.github.dl4p1n.waypoint.data.budget.ImportMatchEntity
import io.github.dl4p1n.waypoint.data.budget.MerchantRuleEntity
import io.github.dl4p1n.waypoint.data.budget.NetWorthSnapshotEntity
import io.github.dl4p1n.waypoint.data.budget.OtherIncomeEntity
import io.github.dl4p1n.waypoint.data.budget.PayDepositEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentEntity
import io.github.dl4p1n.waypoint.data.budget.RepaymentShareEntity
import io.github.dl4p1n.waypoint.data.budget.ScheduleEntity
import io.github.dl4p1n.waypoint.data.budget.WaitEntity
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import io.github.dl4p1n.waypoint.find.PurchaseSearch as FindPurchaseSearch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

/**
 * The Budget page's data on the shared database, for both phones: everything it reads as one [BudgetData], read again
 * whenever a budget table, a synced setting or the work hours change, and its changes. Each change reads the data, asks
 * [BudgetOps] what to write, and writes it in one transaction as plain Room writes, so the sync triggers log them and
 * fill in uid and changed_at. Bank rows come only through sync (the PC talks to the bank, docs/design/sync-design.md 1.9).
 *
 * [clock] is the phone's local wall time, and [zoneNow] the zone it's in, read each time it's needed, so a phone that
 * changes time zone while the app runs reads Budget's days in the new one. [profiles] are the bank profiles the PC
 * sent, which change how purchases and balances read; each one is also adopted as [BankProfiles.current].
 * [monthFirstRegion] says whether the phone's region writes the month first in a date, for a bank file whose dates read
 * both ways.
 */
class BudgetStore(
  private val db: WaypointDatabase,
  private val clock: () -> LocalDateTime,
  private val zoneNow: () -> TimeZone = { TimeZone.currentSystemDefault() },
  private val profiles: Flow<BankProfiles> = flowOf(BankProfiles.NONE),
  private val monthFirstRegion: () -> Boolean = { true },
) {
  /** A store in one fixed [zone], as the tests use. */
  constructor(
    db: WaypointDatabase,
    clock: () -> LocalDateTime,
    zone: TimeZone,
    profiles: Flow<BankProfiles> = flowOf(BankProfiles.NONE),
    monthFirstRegion: () -> Boolean = { true },
  ) : this(db, clock, { zone }, profiles, monthFirstRegion)

  /** The zone the phone is in now. */
  val zone: TimeZone get() = zoneNow()

  private val dao = db.budget()

  fun now(): LocalDateTime = clock()

  /** Told of payment app money read from a file on this phone, before it's kept: its reply says so, so no notification does (notify.MoneyNotices). */
  var paymentsImported: suspend (List<RepaymentRow>) -> Unit = {}

  /** The budget as it is, again after every change to it, to the work hours, to a work calendar's shifts, or to the bank profiles. */
  fun observe(): Flow<BudgetData> =
    combine(dao.observeChanges(), db.evening().observeWeekly(), db.calendars().observeWorkShifts().distinctUntilChanged(), profiles) { changes, _, _, bank ->
        BankProfiles.adopt(bank)
        changes
      }
      .conflate()
      .map { snapshot() }

  /** Everything the budget reads, at one moment. */
  suspend fun snapshot(): BudgetData = db.useReaderConnection { connection -> connection.deferredTransaction { read() } }

  /**
   * The Budget page for [month] as it is now, read again after every change. Reading it is also when today's net
   * worth is kept ([keepNetWorth]), as on the PC.
   */
  fun observePage(month: LocalDate): Flow<BudgetPage> =
    observe().map { data ->
      val now = clock()
      keepNetWorth(data, now.date)
      BudgetPage.read(data, month, now.date, zone, now)
    }

  /**
   * Keeps today's net worth and its parts, as the PC does whenever today's budget is worked out
   * (RecordNetWorthSnapshot). Without it a day the PC was off, or every day on a phone used on its own, was missing
   * from the trend, the monthly change and Monthly summary. There's one row a day: today's is written again only
   * when a figure in it changed, and nothing is kept while there are no accounts. The row syncs and joins the PC's
   * for the same day. Figures are compared, not the text of the parts, since the PC writes the same parts with
   * other escapes and the two would otherwise keep rewriting each other's row.
   */
  private suspend fun keepNetWorth(data: BudgetData, today: LocalDate) {
    val accounts = BudgetBook(data, zone, null).currentAccounts(today)
    if (accounts.isEmpty()) return
    val snapshot = NetWorthSnapshot.from(today, accounts)
    val day = today.toString()
    fun same(assets: Long, owed: Long, parts: String) = assets == snapshot.assetsCents && owed == snapshot.owedCents && readParts(parts) == snapshot.parts
    if (data.netWorthSnapshots.any { it.day == day && same(it.assetsCents, it.owedCents, it.parts) }) return
    write {
      val kept = dao.allNetWorthSnapshots().filter { it.day == day }
      if (kept.any { same(it.assetsCents, it.owedCents, it.parts) }) return@write
      val parts = JsonObject(snapshot.parts.mapValues { JsonPrimitive(it.value) }).toString()
      val row = kept.firstOrNull()
      if (row == null) {
        dao.insertNetWorthSnapshot(NetWorthSnapshotEntity(day = day, assetsCents = snapshot.assetsCents, owedCents = snapshot.owedCents, parts = parts))
      } else {
        dao.updateNetWorthSnapshot(row.copy(assetsCents = snapshot.assetsCents, owedCents = snapshot.owedCents, parts = parts))
      }
    }
  }

  /** A kept row's parts by account name, or null when they can't be read, so the row is written again. */
  private fun readParts(json: String): Map<String, Long>? =
    runCatching { Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.long } }.getOrNull()

  /** To do's money line ("Safe to spend today: $12.00"), or null when there's none to show. */
  fun observeSafeToSpendLine(): Flow<String?> = observe().map { BudgetLinks.safeToSpendLine(it, clock().date, zone) }

  /** What's left this week across the weekly categories, or null when no category is weekly. */
  fun observeLeftThisWeek(): Flow<Long?> = observe().map { BudgetLinks.leftThisWeek(it, clock().date, zone) }

  /** Where a purchase shows on the Budget page, for Find anywhere to open it there. Null when it isn't counted. */
  suspend fun place(purchaseId: Long): PurchasePlace? = BudgetLinks.place(snapshot(), purchaseId, zone)

  /**
   * Find anywhere's purchase search over the budget as it is now, as the Android app's FindRepository makes it: give
   * it to FindStore's readPurchases, which asks for a new one each search.
   */
  suspend fun purchaseSearch(): FindPurchaseSearch {
    val data = snapshot()
    val today = clock().date
    return FindPurchaseSearch { words, limit -> BudgetLinks.find(data, words, today, limit, zone) }
  }

  /** Everything the budget reads as it is now, with the bank profiles the PC sent: for what's read outside the page, such as notifications. */
  suspend fun current(): BudgetData {
    BankProfiles.adopt(profiles.first())
    return snapshot()
  }

  /**
   * Marks the wait [uid] as checked in, as the PC's TakeWaitCheckIns, which syncs. True only for the call that marked it,
   * so one wait is said to be over once.
   */
  suspend fun checkInWait(uid: String): Boolean = write {
    val wait = dao.allWaits().firstOrNull { it.uid == uid && !it.checkedIn } ?: return@write false
    dao.updateWait(wait.copy(checkedIn = true))
    true
  }

  /** A purchase parked by a typed line: what to say, and the wait list row Undo takes off. */
  data class Parked(val id: Long, val message: String)

  /** Parks a typed "I want headphones for $80" on the wait list for the default wait, as the PC does. */
  suspend fun park(want: Want): Parked = write {
    val at = clock()
    val data = read()
    val hours = BudgetBook(data, zone, null).defaultWaitHours().coerceIn(1, BudgetMath.MAX_WAIT_HOURS)
    val result = BudgetOps(data, at.date, at, zone).addWait(want.name, want.cents, hours.toString(), "")
    result.writes.forEach { apply(it) }
    Parked(dao.allWaits().last().id, result.reply.text)
  }

  /** Undo for [park]: takes the wait off again, unless it has been decided since. The reply is the PC's. */
  suspend fun unpark(id: Long): String = write {
    val wait = dao.allWaits().firstOrNull { it.id == id && it.decision == null } ?: return@write "That's already off the wait list"
    dao.deleteWait(wait)
    "Took ${wait.description} off the wait list"
  }

  /**
   * Makes one change: [op] reads the budget as it is now, and what it says to write is written in the same
   * transaction. The reply carries a purchase it added, so the page can offer to take it back.
   */
  suspend fun change(op: BudgetOps.() -> OpResult?): OpReply? {
    BankProfiles.adopt(profiles.first())
    return write {
      val at = clock()
      val result = BudgetOps(read(), at.date, at, zone).op() ?: return@write null
      var added: Long? = null
      result.writes.forEach { write -> apply(write)?.let { added = it } }
      if (added != null) result.reply.copy(itemId = added) else result.reply
    }
  }

  /** A question that changes nothing, such as "Can I afford this?". */
  suspend fun <T> ask(question: BudgetOps.() -> T): T {
    BankProfiles.adopt(profiles.first())
    val data = snapshot()
    val at = clock()
    return BudgetOps(data, at.date, at, zone).question()
  }

  /**
   * Imports bank files picked on the phone, as the PC's Import card or bank CSV does: each file is read and applied in
   * turn, one that can't be read is said and doesn't stop the others, and the reply is the PC's. [files] holds each
   * file's text, or why it couldn't be opened ([StatementFile.read] makes one from a file's bytes). All of it is one
   * write, read with the bank profiles the PC sent (or its built-in ones). Call it off the main thread: a large file
   * takes a while to read. [ImportDone.questions] says how many payments from the payment app now wait to be asked
   * about.
   *
   * A file whose dates read both ways may have to be asked about first. Then nothing is stored, and
   * [ImportDone.unclear] says which file and why: ask, and call this again with every answer so far in [orders], by the
   * file's place in [files], null for one to leave out. A card file that doesn't show whether its amounts are purchases
   * or refunds is asked about the same way, with the answers in [minus].
   */
  suspend fun importStatements(files: List<StatementFile>, orders: Map<Int, DateOrder?> = emptyMap(), minus: Map<Int, MinusIs?> = emptyMap()): ImportDone {
    val bank = profiles.first()
    BankProfiles.adopt(bank)
    return write {
      val at = clock()
      val data = read()
      val results = mutableListOf<ImportResult>()
      val problems = mutableListOf<String>()
      var unclear: UnclearFile? = null
      val writes =
        BankProfiles.use(bank) {
          val engine = StatementImport(data, at.date, at, zone, monthFirstRegion = monthFirstRegion())
          for ((index, file) in files.withIndex()) {
            val text = file.text
            if (text == null) {
              problems += file.problem ?: OPEN_PROBLEM
              continue
            }
            if (index in orders && orders[index] == null) {
              problems += DateOrderUnclear.NOT_PICKED
              continue
            }
            if (index in minus && minus[index] == null) {
              problems += MinusUnclear.NOT_PICKED
              continue
            }
            try {
              results += engine.importStatement(text, orders[index], minus[index], file.before)
            } catch (problem: DateOrderUnclear) {
              unclear = UnclearFile(index, problem)
              break
            } catch (problem: MinusUnclear) {
              unclear = UnclearFile(index, minus = problem)
              break
            } catch (problem: StatementProblem) {
              problems += problem.message ?: OPEN_PROBLEM
            }
          }
          engine.writes.toList()
        }
      unclear?.let { return@write ImportDone("", 0, it) }
      writes.filterIsInstance<BudgetWrite.AddRepayment>().takeIf { it.isNotEmpty() }?.let { added -> paymentsImported(added.map { it.row }) }
      writes.forEach { apply(it) }
      ImportDone(ImportReply.describe(results, problems), results.sumOf { it.questions })
    }
  }

  /** Everything the budget reads; inside a transaction, so it's one moment. */
  private suspend fun read(): BudgetData {
    val evening = db.evening()
    return BudgetData(
      expenses = dao.allExpenses().map { ExpenseRow(it.id, it.title, it.dueDate, it.amountCents, it.category, it.oneOff, it.reimbursedCents, it.importKey, it.account, it.createdAt, it.canceled, it.uid) },
      categories = dao.allCategorys().map { CategoryRow(it.name, it.monthlyCents, it.period, it.position, it.id) },
      accounts = dao.allAccounts().map { AccountRow(it.name, it.kind, it.balanceCents, it.updatedOn, it.limitCents, it.closeDay, it.autopayDay, it.alertCents, it.setAt, it.position, it.id) },
      merchantRules = dao.allMerchantRules().map { MerchantRuleRow(it.match, it.category, it.id) },
      waitList = dao.allWaits().map { WaitRow(it.id, it.description, it.priceCents, it.addedAt, it.hours, it.reason, it.decision, it.checkedIn, it.uid) },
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
      workCalendar = db.calendars().workShifts(),
      preferences = dao.preferences().filter { it.uid.startsWith(PREF) }.associate { it.uid.removePrefix(PREF) to it.value },
      // A to-do's amount lives on the PC, and sync holds it here to send back. The forecast reads it from there, so
      // a repeating to-do with an amount is a bill on the phone as it is on the PC (GetForecastSchedule).
      openItems = heldAmounts().let { amounts -> evening.openItems(BudgetBook.OPEN_KINDS).map { OpenItemRow(it.id, it.title, it.kind, it.dueDate, amounts[it.uid], it.recurrence, it.dueTime, it.usualDate) } },
      // The phone keeps no capture times, so "What's helping" starts from the first purchase written down.
      firstUsedOn = null,
    )
  }

  /** The amount the PC keeps on each to-do that has one, by the to-do's uid. One that can't be read counts as none. */
  private suspend fun heldAmounts(): Map<String, Long> =
    dao.heldItemMoney().mapNotNull { row ->
      val cents = runCatching { Json.parseToJsonElement(row.held).jsonObject["amount_cents"]?.jsonPrimitive?.longOrNull }.getOrNull()
      cents?.let { row.uid to it }
    }.toMap()

  /** Writes one change. Returns the new purchase's id when it adds one. */
  private suspend fun apply(write: BudgetWrite): Long? {
    when (write) {
      is BudgetWrite.AddExpense ->
        return dao.insertExpense(ExpenseEntity(title = write.title, dueDate = write.dueDate.toString(), amountCents = write.amountCents, category = write.category, createdAt = write.createdAt))
      is BudgetWrite.SetExpenseCategory -> expense(write.id)?.let { dao.updateExpense(it.copy(category = write.category)) }
      is BudgetWrite.CategorizeMatching ->
        dao.allExpenses().filter { write.covers(it.title) && it.category != write.category }.forEach { dao.updateExpense(it.copy(category = write.category)) }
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
      is BudgetWrite.DeleteAccount -> dao.allAccounts().firstOrNull { it.name == write.name }?.let { dao.deleteAccount(it) }
      is BudgetWrite.RestoreAccount -> {
        val row = write.account
        if (dao.allAccounts().none { it.name.equals(row.name, ignoreCase = true) }) {
          dao.insertAccount(
            BudgetAccountEntity(
              name = row.name, kind = row.kind, balanceCents = row.balanceCents, updatedOn = row.updatedOn, limitCents = row.limitCents, closeDay = row.closeDay,
              autopayDay = row.autopayDay, alertCents = row.alertCents, setAt = row.setAt, position = row.position,
            )
          )
        }
      }
      is BudgetWrite.SaveMerchantRule -> {
        val existing = dao.allMerchantRules().firstOrNull { it.match == write.match }
        if (existing == null) dao.insertMerchantRule(MerchantRuleEntity(match = write.match, category = write.category)) else dao.updateMerchantRule(existing.copy(category = write.category))
      }
      is BudgetWrite.DeleteMerchantRule -> dao.allMerchantRules().firstOrNull { it.match == write.match }?.let { dao.deleteMerchantRule(it) }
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
      is BudgetWrite.SetCheckingCents -> dao.checkingByKey(write.importKey).forEach { dao.updateCheckingActivity(it.copy(cents = write.cents)) }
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
          dao.insertRepayment(
            RepaymentEntity(importKey = row.importKey, payer = row.payer, cents = row.cents, note = row.note, receivedOn = row.receivedOn, status = row.status, rest = row.rest,
              sameMoney = row.sameMoney, answerId = row.answerId, alsoKey = row.alsoKey)
          )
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
    dao.allExpenses().filter { it.category?.lowercase() == from.lowercase() && it.category != to }.forEach { dao.updateExpense(it.copy(category = to)) }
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

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }

  /** What importing bank files said, and how many payments it brought to ask about. */
  data class ImportDone(val reply: String, val questions: Int, val unclear: UnclearFile? = null)

  /** The file at [index] of those picked, whose dates have to be asked about, or whether its amounts are purchases or refunds. */
  data class UnclearFile(val index: Int, val dates: DateOrderUnclear? = null, val minus: MinusUnclear? = null)

  private companion object {
    const val PREF = "pref:"

    /** Said for a file that couldn't be opened, when nothing better is known. */
    const val OPEN_PROBLEM = "That file couldn't be opened."
  }
}

/**
 * A bank file the user picked: its text, or why it couldn't be opened. [before] is how the text read before files that
 * aren't UTF-8 were told apart, when that differs ([BankFile.before]).
 */
data class StatementFile(val text: String?, val problem: String? = null, val before: String? = null) {
  companion object {
    /**
     * A picked file's bytes, as the Android app reads them: over [StatementText.MAX_BYTES] it isn't read, and the text
     * is decoded as the PC's StatementText decodes it. [name] is how the file is named in what's said.
     */
    fun read(name: String, bytes: ByteArray): StatementFile =
      if (bytes.size > StatementText.MAX_BYTES) StatementFile(null, StatementText.tooBig(name)) else StatementText.read(bytes).let { StatementFile(it.text, null, it.before) }

    /** A file that couldn't be opened, in the Android app's words. */
    fun unreadable(name: String): StatementFile = StatementFile(null, "$name couldn't be opened.")
  }
}
