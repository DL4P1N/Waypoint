package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.math.abs
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The PC's WaypointDatabase reads for the budget (WaypointDatabase.Budget.cs, .Pay.cs, .Bills.cs, .Savings.cs,
 * .CreditScores.cs, .NetWorth.cs, .Transfers.cs, .Outcomes.cs, .ImportMatches.cs), done over [BudgetData] instead of
 * SQL, with the same filters and the same order.
 *
 * The bank profiles are the PC's, as it sent them ([BankProfiles.current]): a purchase's source is its account's short
 * name, checking rows that read as a savings descriptor move the first savings account (SavingsActivity), and rows
 * that read as the brokerage's checking descriptor, in an export or in what bank sync on the PC saw, move the cushion
 * (CushionActivity). Until the PC sends them, no wording ties checking rows to either, and accounts show their own
 * names.
 *
 * [now] is the time of day when [BudgetPage.read] is asked for today. The PC then keeps today's net worth, which the
 * trend and summary read back, so it's added here the same way without writing anything.
 */
internal class BudgetBook(private val data: BudgetData, private val zone: TimeZone, private val now: LocalDateTime?) {
  private val expensesByUid = data.expenses.filter { it.uid.isNotEmpty() }.associateBy { it.uid }
  private val matchesByKey = data.importMatches.groupBy { it.importKey }
  private val repaymentsByKey = data.repayments.associateBy { it.importKey }

  /**
   * Shares that count, by their answer's ID: a share counts only while its answer_id is its payment's answer_id, so
   * when both devices answered before they synced, the answer that stayed brings only its own shares. Null never counts.
   */
  private val sharesByAnswer: Map<String, List<RepaymentShareRow>> = data.repaymentShares.filter { it.answerId != null }.groupBy { it.answerId!! }

  /** A payment's shares that count, in the order they were kept. */
  private fun sharesOf(row: RepaymentRow): List<RepaymentShareRow> = row.answerId?.let { sharesByAnswer[it] }.orEmpty().sortedBy { it.id }

  /** Shares of payment app money answered as paid back, by purchase uid. A share whose payment isn't repaid doesn't count. */
  private val sharedByItem: Map<String, Long> = data.repayments.filter { it.status == PaymentAppAnswers.PAID_BACK }.flatMap(::sharesOf)
    .groupBy { it.itemUid }.mapValues { (_, shares) -> shares.sumOf { it.cents } }

  // ---- Categories and accounts ----

  fun categories(): List<BudgetCategory> =
    data.categories.sortedWith(compareBy<CategoryRow> { it.position }.thenBy { it.name })
      .map { BudgetCategory(it.name, it.monthlyCents, BudgetPeriod.valueOf(it.period)) }

  fun accounts(): List<BudgetAccount> =
    data.accounts.sortedWith(compareBy<AccountRow> { it.position }.thenBy { it.name }).map { row ->
      BudgetAccount(
        row.name,
        AccountKind.valueOf(row.kind),
        row.balanceCents,
        LocalDate.parse(row.updatedOn.trim().take(10)),
        row.limitCents,
        row.closeDay,
        row.autopayDay,
        row.alertCents,
        row.setAt?.let(::moment),
      )
    }

  /** A DateTimeOffset as the PC writes it. One without an offset is wall time here, as DateTimeOffset.Parse reads it. */
  private fun moment(text: String): Instant? {
    val trimmed = text.trim()
    parseOffsetMoment(trimmed)?.let { return it }
    return BudgetText.wallTime(trimmed, zone)?.atZone(zone)
  }

  // ---- Purchases ----

  /** The day a purchase counts on: its date, or the day it was written down. */
  private fun spendDay(row: ExpenseRow): LocalDate? = BudgetText.date(row.dueDate ?: row.createdAt.take(10))

  /** CountedSql: not an imported row matched to a purchase still counted. A typed match that was deleted lets it count. */
  internal fun counted(row: ExpenseRow): Boolean {
    val key = row.importKey ?: return true
    return matchesByKey[key].orEmpty().none { match ->
      val matched = expensesByUid[match.itemUid] ?: return@none false
      !match.typed || !matched.canceled
    }
  }

  /** OnCardSql: a row matched to a typed purchase still moves its card, and a second copy of an alert or CSV row doesn't. */
  private fun onCard(row: ExpenseRow): Boolean {
    val key = row.importKey ?: return true
    return matchesByKey[key].orEmpty().none { !it.typed }
  }

  /**
   * A purchase's repaid part (RepaidSql): what was recorded on it, plus shares of payment app money that paid it back,
   * never past what's left of the charge. Worked out each time, so a changed answer never counts money twice.
   */
  fun repaid(row: ExpenseRow): Long {
    val shared = sharedByItem[row.uid] ?: 0L
    return row.reimbursedCents + minOf(maxOf((row.amountCents ?: 0L) - row.reimbursedCents, 0L), shared)
  }

  /** The purchases in a date range, oldest first or newest first (ReadSpending). */
  fun spending(from: LocalDate, through: LocalDate, newestFirst: Boolean = false): List<SpendingRow> {
    val rows = data.expenses.mapNotNull { row ->
      val day = spendDay(row) ?: return@mapNotNull null
      if (row.canceled || row.amountCents == null || day < from || day > through || !counted(row)) return@mapNotNull null
      day to row
    }
    val ordered = if (newestFirst) rows.sortedWith(compareByDescending<Pair<LocalDate, ExpenseRow>> { it.first }.thenByDescending { it.second.id })
    else rows.sortedWith(compareBy<Pair<LocalDate, ExpenseRow>> { it.first }.thenBy { it.second.id })

    return ordered.map { (date, row) ->
      val source = row.account?.let { BankProfiles.current.shortNameOf(it) } ?: SpendingRow.TYPED_SOURCE
      val written = BudgetText.wallTime(row.createdAt, zone)
      SpendingRow(
        date,
        row.title,
        row.amountCents!!,
        if (row.category == BudgetMath.UNCATEGORIZED) BudgetMath.UNCATEGORIZED_LABEL else row.category ?: BudgetMath.DEFAULT_CATEGORY,
        row.oneOff,
        repaid(row),
        source,
        if (source == SpendingRow.TYPED_SOURCE && written != null && written.date == date) written.time else null,
        row.id,
        row.uid,
      )
    }
  }

  /** Total expenses in a date range. Checked-off expenses count, and canceled ones and one-offs don't. */
  private fun spentCents(from: LocalDate, through: LocalDate): Long = data.expenses.sumOf { row ->
    val day = spendDay(row)
    if (day == null || row.canceled || row.oneOff || row.amountCents == null || day < from || day > through || !counted(row)) 0L
    else row.amountCents - repaid(row)
  }

  // ---- Safe to spend ----

  private fun spendingSoFar(today: LocalDate): Triple<Long, Long, Long>? {
    val budget = BudgetText.parseLong(data.preferences[MONTHLY_BUDGET_KEY]) ?: return null
    val monthStart = today.withDayOfMonth(1)
    val spentToday = spentCents(today, today)
    val spentBefore = if (today > monthStart) spentCents(monthStart, today.minusDays(1)) else 0
    return Triple(budget, spentBefore, spentToday)
  }

  fun safeToSpend(today: LocalDate): Long? = spendingSoFar(today)?.let { Briefing.safeToSpendToday(it.first, it.second, it.third, today) }

  fun safeToSpendReason(today: LocalDate): String? = spendingSoFar(today)?.let { Briefing.safeToSpendReason(it.first, it.second, it.third, today) }

  // ---- Balances ----

  /** A card's balance on a day, from its last confirmed balance plus the purchases and payments either side of it. */
  fun cardBalance(card: BudgetAccount, on: LocalDate): Long {
    val anchor = card.updatedOn
    val late = lateAlerts(card)
    return if (on >= anchor) card.balanceCents + cardActivity(card.name, anchor, on) + late
    else card.balanceCents - (cardActivity(card.name, on, anchor) - late)
  }

  /**
   * Alert purchases from the day a card's balance was set, written down after the moment it was set. A bank sync row
   * isn't one: it's written down when the sync ran, which says nothing of when the card was charged, and a balance
   * typed that day may well hold it.
   */
  private fun lateAlerts(card: BudgetAccount): Long {
    val setAt = card.setAt?.wallTimeIn(zone) ?: return 0
    if (setAt.date != card.updatedOn) return 0
    val day = card.updatedOn
    return data.expenses.sumOf { row ->
      val key = row.importKey
      val written = BudgetText.wallTime(row.createdAt, zone)
      if (row.account == card.name && !row.canceled && BudgetText.date(row.dueDate) == day && onCard(row) &&
        key != null && !CardFile.isFileKey(key) && !key.startsWith(StatementImport.BANK_KEY_PREFIX, ignoreCase = true) && written != null && written > setAt
      ) row.amountCents ?: 0L else 0L
    }
  }

  /** Charges minus payments after one day, through another. */
  private fun cardActivity(account: String, after: LocalDate, through: LocalDate): Long {
    val charges = data.expenses.sumOf { row ->
      val day = BudgetText.date(row.dueDate)
      if (row.account == account && !row.canceled && day != null && day > after && day <= through && onCard(row)) row.amountCents ?: 0L else 0L
    }
    val payments = data.cardPayments.sumOf { payment ->
      val day = BudgetText.date(payment.paidOn)
      if (payment.account == account && day != null && day > after && day <= through) payment.cents else 0L
    }
    return charges - payments
  }

  /** The net of checking activity after one day, through another. */
  private fun checkingActivity(after: LocalDate, through: LocalDate): Long = data.checkingActivity.sumOf { row ->
    val day = BudgetText.date(row.postedOn)
    if (day != null && day > after && day <= through) row.cents else 0L
  }

  /**
   * Paychecks typed ("I got paid") on the day checking's balance was set, after the moment it was set, which the
   * balance can't have held. Setting the balance again, the same day or later, leaves them out, so one is never counted
   * on top of a balance that has it. When either moment isn't known nothing can say which came first, so it's left out.
   */
  private fun lateTypedPay(checking: BudgetAccount, today: LocalDate): Long {
    val setAt = checking.setAt?.wallTimeIn(zone) ?: return 0
    if (checking.updatedOn > today || setAt.date != checking.updatedOn) return 0
    return data.checkingActivity.sumOf { row ->
      val typed = if (row.importKey.startsWith("typed|") && BudgetText.date(row.postedOn) == checking.updatedOn) BudgetMath.typedPayAt(row.description) else null
      if (typed != null && typed > setAt) row.cents else 0L
    }
  }

  /**
   * Accounts as they stand today, with card, checking, cushion and savings balances brought up to date. Transfers to
   * savings can't say which savings account they went to, so only the first one follows them. A card whose autopay
   * fell today, or since the balances were set, with no payment seen is marked as still owing it ([DueNow.autopays]).
   */
  fun currentAccounts(today: LocalDate): List<BudgetAccount> {
    val accounts = DueNow.autopays(today, accounts(), paidRows(today))
    val savings = accounts.firstOrNull { it.kind == AccountKind.Savings }
    return accounts.map { account ->
      when {
        account.kind == AccountKind.Card -> account.copy(balanceCents = cardBalance(account, today))
        account.kind == AccountKind.Checking -> account.copy(balanceCents = account.balanceCents + checkingActivity(account.updatedOn, today) + lateTypedPay(account, today))
        account.kind == AccountKind.Cushion -> account.copy(balanceCents = account.balanceCents + cushionActivity(account.updatedOn, today))
        account.kind == AccountKind.Savings && account == savings -> account.copy(balanceCents = account.balanceCents + savingsActivity(account.updatedOn, today))
        else -> account
      }
    }
  }

  /**
   * Money moved from checking to savings after one day, through another, less what came back (SavingsActivity): rows
   * that read as savings in checking's export, and in what bank sync on the PC saw move between checking and savings.
   * It's the same money checking counts, the other way round, so the move leaves net worth where it was. The same
   * transfer in both counts once ([TransferCheck.savingsMoved]). The wording is matched ignoring case as SQLite's upper()
   * does, which only folds A to Z.
   */
  private fun savingsActivity(after: LocalDate, through: LocalDate): Long {
    val descriptors = BankProfiles.current.savingsDescriptors.filter { it.trim().isNotEmpty() }.map(::asciiUpper)
    if (descriptors.isEmpty()) return 0
    // Rows from a little before the balance day too, so a bank sync row that's one of theirs isn't counted again.
    val from = after.minusDays(TransferCheck.SAME_MONEY_DAYS.toLong())
    val exported = data.checkingActivity.mapNotNull { row ->
      val day = BudgetText.date(row.postedOn) ?: return@mapNotNull null
      val description = asciiUpper(row.description)
      if (day >= from && day <= through && descriptors.any { description.contains(it) } &&
        !row.importKey.startsWith("alert|", ignoreCase = true) && !row.importKey.startsWith("typed|", ignoreCase = true)
      ) {
        row.id to TransferSighting(day, -row.cents, row.description, false)
      } else {
        null
      }
    }.sortedWith(compareBy<Pair<Long, TransferSighting>> { it.second.date }.thenBy { it.first }).map { it.second }
    val synced = bankTransfers().sightings.filter { row ->
      row.date >= from && row.date <= through && descriptors.any { asciiUpper(row.description).contains(it) }
    }
    return TransferCheck.savingsMoved(after, exported + synced)
  }

  /**
   * Money moved to the brokerage after one day, through another (CushionActivity): rows that read as the brokerage in
   * a checking export, matched with their case as SQLite's instr() does, and in what bank sync on the PC saw leave
   * checking, matched ignoring case as an import does, since Teller writes its own wording. The same transfer in both
   * counts once, and one whose deposit email was already added to the cushion is left out ([TransferCheck.cushionMoved]).
   */
  private fun cushionActivity(after: LocalDate, through: LocalDate): Long {
    val descriptors = BankProfiles.current.brokerageCheckingDescriptors
    if (descriptors.isEmpty()) return 0
    val rowsFrom = after.minusDays(2L * CUSHION_MATCH_DAYS)
    val exported = data.checkingActivity.mapNotNull { row ->
      val day = BudgetText.date(row.postedOn) ?: return@mapNotNull null
      if (day > rowsFrom && day <= through && descriptors.any { row.description.contains(it) } && !row.importKey.startsWith("alert|", ignoreCase = true)) {
        row.id to TransferSighting(day, -row.cents, row.description, false)
      } else {
        null
      }
    }.sortedWith(compareBy<Pair<Long, TransferSighting>> { it.second.date }.thenBy { it.first }).map { it.second }

    val synced = bankTransfers().sightings.filter { row ->
      row.cents > 0 && row.date > rowsFrom && row.date <= through && descriptors.any { row.description.contains(it, ignoreCase = true) }
    }

    val emailsFrom = after.minusDays(3L * CUSHION_MATCH_DAYS)
    val emailsThrough = through.plusDays(CUSHION_MATCH_DAYS.toLong())
    val emails = data.brokerageDeposits.mapNotNull { row ->
      val day = BudgetText.date(row.receivedOn) ?: return@mapNotNull null
      if (day >= emailsFrom && day <= emailsThrough) row.id to TransferSighting(day, row.cents, "", true) else null
    }.sortedWith(compareBy<Pair<Long, TransferSighting>> { it.second.date }.thenBy { it.first }).map { it.second }

    return TransferCheck.cushionMoved(after, exported + synced + emails)
  }

  /** Upper case as SQLite's upper() makes it: only a to z change. */
  private fun asciiUpper(text: String): String = buildString(text.length) { for (c in text) append(if (c in 'a'..'z') c - 32 else c) }

  fun staleBalances(today: LocalDate): String? = BudgetReport.staleLine(accounts(), today)

  // ---- Schedule and pay ----

  fun schedule(): List<ScheduledItem> {
    val calendar = data.payCalendar.sortedBy { it.payOn }.groupBy { it.scheduleId }
      .mapValues { (_, rows) -> rows.mapNotNull { BudgetText.date(it.payOn) } }
    // A bill keeps the name of a card taken off the budget, so putting the card back puts the bill back on it. Until
    // then it comes out of checking, and reads that way.
    val cards = data.accounts.filter { it.kind == AccountKind.Card.name }.map { it.name }
    return data.schedule.sortedBy { it.id }.map { row ->
      ScheduledItem(
        row.label,
        row.amountCents,
        row.days.split(',').filter { it.isNotEmpty() }.map { it.trim().toInt() },
        row.earlierOnWeekend,
        PayPattern.valueOf(row.pattern),
        BudgetText.date(row.anchor),
        row.id,
        calendar[row.id],
        row.account?.takeIf { name -> cards.any { it.equals(name, ignoreCase = true) } },
      )
    }
  }

  fun payDeposits(): List<PayDeposit> = data.payDeposits.sortedBy { it.receivedOn }
    .map { PayDeposit(it.label, LocalDate.parse(it.dueOn.take(10)), LocalDate.parse(it.receivedOn.take(10)), it.cents, it.typedKey != null) }

  /**
   * Dollars an hour, which paychecks are estimated from when there are shifts to go on, or null until the user sets
   * one under Work hours: a made-up rate would be a made-up paycheck (the PC's GetHourlyRate).
   */
  fun hourlyRate(): Decimal? = BudgetText.parseDecimal(data.preferences[HOURLY_RATE_KEY])?.takeIf { it.signum() > 0 }

  /** The take-home share, days to payday, checking minimum and cushion target in use (the PC's GetMoneyNumbers). */
  fun moneyNumbers(): MoneyNumbers = MoneyNumbers.read { data.preferences[it] }

  /** The shifts on a date as pay counts them: typed hours, and the shifts in calendars set to Usually Work shift ([PayShifts]). */
  fun shifts(date: LocalDate): List<WorkShift> = payShifts(date)

  private val payShifts: (LocalDate) -> List<WorkShift> by lazy {
    fun local(at: String) = Instant.parse(at).toLocalDateTime(zone)
    PayShifts.join(data.workCalendar.map { WorkCalendarShift(it.calendar, local(it.startAt), local(it.endAt)) }, ::typedShifts)
  }

  /** That date's own hours when it has any, or else that weekday's usual hours, and whether they're the date's own. */
  private fun typedShifts(date: LocalDate): Pair<List<WorkShift>, Boolean> {
    val dated = data.workDates.filter { BudgetText.date(it.workDate) == date }.map { it.startTime to it.endTime }
    val hours = dated.ifEmpty { data.workHours.filter { it.day == BudgetText.dayName(date.dayOfWeek) }.map { it.startTime to it.endTime } }
    return hours.filter { it.first != null }
      .map { WorkShift(date, BudgetText.time(it.first!!), BudgetText.time(it.second!!)) }
      .sortedBy { it.start } to dated.isNotEmpty()
  }

  fun mainPaycheck(schedule: List<ScheduledItem> = schedule()): ScheduledItem? {
    val income = schedule.filter { it.amountCents > 0 && it.pattern != PayPattern.Once }
    return income.firstOrNull { it.label.contains("pay", ignoreCase = true) } ?: income.firstOrNull()
  }

  /**
   * The schedule plus any open repeating to-do that carries an amount, on the day it's due and each time it repeats
   * after that ([BudgetMath.repeatDates]). A to-do named like a bill on the schedule is that bill. Once an hourly rate is set, the main paycheck is estimated from the shifts in each
   * pay period; without one it keeps its flat amount. A transfer already seen leaving checking ahead of its date is
   * left out for that date, since the balance is already down by it. A bill that fell due today, or since its balance
   * was set, and that no bank has shown paid is marked as still owed ([DueNow.bills]), and so is an open to-do that's
   * due or overdue, which is unpaid until it's checked off.
   */
  fun forecastSchedule(today: LocalDate): List<ScheduledItem> {
    val saved = schedule()
    val main = mainPaycheck(saved)
    val rate = hourlyRate()
    val numbers = moneyNumbers()
    val sent =
      if (saved.any(TransferCheck::watches)) TransferCheck.seenEarly(today, saved, scheduleAddedOn(), transferSightings(today.minusDays((TransferCheck.LOOK_BACK_DAYS + 7).toLong())))
      else emptyMap()
    val schedule = saved
      .map { if (main != null && it.id == main.id && rate != null) PayEstimate.withEstimates(it, today, BudgetMath.FORECAST_DAYS, rate, numbers, ::shifts) else it }
      .map { item -> sent[item.id]?.let { item.copy(sent = it) } ?: item }
    val billNames = schedule.filter { it.isBill }.map { it.label }
    val open = data.openItems.sortedBy { it.id }.sortedWith(
      compareBy<OpenItemRow> { BudgetText.date(it.dueDate) == null }
        .thenBy { BudgetText.date(it.dueDate) }
        .thenBy { item -> BudgetText.date(item.dueDate)?.let { day -> item.dueTime?.let { day.atTime(BudgetText.time(it)) } } ?: LATEST_MOMENT },
    )
    val bills = open
      .filter { it.recurrence != null && BudgetText.date(it.dueDate) != null && (it.amountCents ?: 0) > 0 && it.kind in OPEN_KINDS }
      .filter { item -> billNames.none { it.equals(item.title, ignoreCase = true) } }
      .mapNotNull { item ->
        val due = BudgetText.date(item.dueDate)!!
        // A way of repeating this version doesn't know is no bill here, as the PC leaves such an item out altogether.
        val recurs = repeatOf(item.recurrence!!) ?: return@mapNotNull null
        ScheduledItem(
          item.title, -item.amountCents!!, emptyList(), pattern = PayPattern.Once, anchor = due,
          dates = BudgetMath.repeatDates(recurs, due, BudgetText.date(item.usualDate), today), owed = if (due <= today) setOf(due) else null,
        )
      }
    return DueNow.bills(today, schedule + bills, accounts(), paidRows(today))
  }

  /** How a to-do repeats, as the PC's Recurrence.TryParse reads it, or null when it can't be read. */
  private fun repeatOf(text: String): Recurrence? = if (text.split('/').size == 3) runCatching { Recurrence.parse(text) }.getOrNull() else null

  /**
   * What the banks have shown in the last few weeks, through a day, for [DueNow] (the PC's GetPaidRows): rows going out
   * in checking's exports, what bank sync on the PC saw leave checking or waiting to (its debit card purchases too),
   * payments to each card, and the purchases on each card as the card's balance counts them. A checking row that's a
   * payment to a card, the same cents as one within a few days, is left to the card's payments.
   */
  private fun paidRows(today: LocalDate): PaidRows {
    val from = today.minusDays(DueNow.ROW_DAYS.toLong())
    fun inRange(day: LocalDate?): Boolean = day != null && day >= from && day <= today
    val seen = bankTransfers()
    val waiting = seen.pending.filter { inRange(it.date) }
    val payments = data.cardPayments.mapNotNull { row -> BudgetText.date(row.paidOn)?.let { PaidRow(it, row.cents, row.account) } }
    val exported = data.checkingActivity.mapNotNull { row ->
      val day = BudgetText.date(row.postedOn)
      if (day == null || row.cents >= 0 || !inRange(day) || row.importKey.startsWith("typed|", ignoreCase = true) || row.importKey.startsWith("alert|", ignoreCase = true) ||
        payments.any { it.cents == -row.cents && abs(it.date.toEpochDay() - day.toEpochDay()) <= StatementImport.PAYMENT_MATCH_DAYS }
      ) {
        null
      } else {
        PaidRow(day, -row.cents)
      }
    }

    // A debit card purchase bank sync brought is money out of checking too. One from an export is already among its rows.
    val accounts = accounts()
    fun purchases(account: BudgetAccount, synced: Boolean): List<Pair<LocalDate, Long>> = data.expenses.mapNotNull { row ->
      val day = BudgetText.date(row.dueDate)
      val cents = row.amountCents ?: 0L
      if (row.account == account.name && !row.canceled && cents > 0 && day != null && inRange(day) && onCard(row) &&
        (!synced || row.importKey?.startsWith(StatementImport.BANK_KEY_PREFIX, ignoreCase = true) == true)
      ) day to cents else null
    }
    val synced = seen.sightings.filter { it.cents > 0 && inRange(it.date) }.map { PaidRow(it.date, it.cents) } +
      waiting.filter { it.card == null } +
      accounts.filter { it.kind == AccountKind.Checking }.flatMap { account -> purchases(account, true).map { PaidRow(it.first, it.second) } }
    val charges = accounts.filter { it.kind == AccountKind.Card }.flatMap { account -> purchases(account, false).map { PaidRow(it.first, it.second, account.name) } }
    return PaidRows(exported, synced, payments.filter { inRange(it.date) } + waiting.filter { it.card != null }, charges)
  }

  /** The next paycheck first, with where its amount comes from, then how paydays are worked out and the last one. */
  fun describePay(today: LocalDate): String {
    val pay = mainPaycheck() ?: return NO_PAY_SCHEDULE
    val deposits = payDeposits()
    val estimated = forecastSchedule(today).firstOrNull { it.id == pay.id } ?: pay
    val date = BudgetMath.nextOccurrence(pay, today.plusDays(1), deposits)
    var how = ""
    val rate = hourlyRate()
    val next = when {
      date == null -> "${pay.label}: about ${BudgetText.money(pay.amountCents)}."
      estimated.amounts?.containsKey(date) == true && rate != null -> {
        how = "How this is worked out: from your shifts at ${BudgetText.money(BudgetText.multiply(rate, Decimal.of(100)).toLong())} an hour." +
          (PayEstimate.explain(pay, date, rate, moneyNumbers(), ::shifts)?.let { " $it" } ?: "") + " "
        "Next pay: about ${BudgetText.wholeDollars(estimated.amountOn(date))} on ${BudgetText.dayAndDate(date)}."
      }
      else -> "Next pay: about ${BudgetText.money(pay.amountCents)} on ${BudgetText.dayAndDate(date)}."
    }

    val dates = pay.dates
    val cadence = if (!dates.isNullOrEmpty() && dates.last() >= today) "Paydays are from your pay calendar through ${BudgetText.short(dates.last())}." else "Paid ${cadence(pay)}."
    val last = deposits.lastOrNull { it.label == pay.label }?.let { " Last confirmed ${BudgetText.short(it.receivedOn)}, ${BudgetText.money(it.cents)}." } ?: ""
    return "$next\n\n$how$cadence$last"
  }

  /** The main paycheck as the pay schedule form starts out, or null with none yet. */
  fun payScheduleForm(today: LocalDate): PayScheduleForm? {
    val pay = mainPaycheck() ?: return null
    val deposits = payDeposits()
    var next = BudgetMath.nextOccurrence(pay, today.plusDays(1), deposits)
    val pattern = when {
      pay.pattern == PayPattern.Weekly -> "weekly"
      pay.pattern == PayPattern.Biweekly -> "biweekly"
      pay.pattern == PayPattern.MonthDays && pay.days.size == 2 -> "twice_monthly"
      pay.pattern == PayPattern.MonthDays && pay.days.size == 1 -> "monthly"
      else -> null
    }

    // A monthly payday that moved earlier for a weekend still means its usual day of the month. One moved back past
    // the start of the month, like the 1st paid on the Friday before, belongs to the next month.
    val moved = next
    if (pattern == "monthly" && moved != null) {
      val month = if (moved.day > pay.days[0]) moved.plusMonths(1) else moved
      next = BudgetMath.onDay(month.year, month.monthValue, pay.days[0])
    }

    val estimated = next != null && forecastSchedule(today).firstOrNull { it.id == pay.id }?.amounts?.containsKey(next) == true
    val dates = pay.dates
    val calendar = if (!dates.isNullOrEmpty() && dates.last() >= today) dates.last() else null
    return PayScheduleForm(pattern, pay.days, next, pay.amountCents, if (estimated) hourlyRate() else null, calendar)
  }

  fun defaultWaitHours(): Int = BudgetText.parseInt(data.preferences[WAIT_HOURS_KEY]) ?: BudgetMath.WAIT_HOURS

  fun bills(): List<ScheduledItem> = schedule().filter { it.isBill }

  fun describeBills(today: LocalDate): String {
    val bills = bills()
    if (bills.isEmpty()) return "There are no bills yet. Tell me one, such as \"my internet bill is \$55 on the 8th\"."
    return bills.joinToString("\n") { bill ->
      val next = BudgetMath.nextOccurrence(bill, today)?.let { ", next ${BudgetText.short(it)}" } ?: ""
      val on = bill.account?.let { " on $it" } ?: ""
      "${bill.label}: ${BudgetText.money(-bill.amountCents)} ${cadence(bill)}$on$next"
    }
  }

  // ---- Wait list and income ----

  fun waitList(): List<WaitItem> = data.waitList.filter { it.decision == null }.sortedBy { it.addedAt }
    .map { WaitItem(it.description, it.priceCents, BudgetText.wallTime(it.addedAt, zone)!!, it.hours, it.reason, it.id) }

  private fun settledWaits(): List<SettledWait> = data.waitList.filter { it.decision != null }.sortedBy { it.addedAt }
    .map { SettledWait(it.description, it.priceCents, BudgetText.wallTime(it.addedAt, zone)!!, it.decision!!) }

  /** Other income in a year, with payment app money answered as earned or given (the PC's GetOtherIncome with MoneyIncomeSql). */
  private fun otherIncome(year: Int): List<OtherIncome> {
    val typed = data.otherIncome.filter { it.receivedOn.take(4) == year.toString() }.sortedBy { it.receivedOn }
      .map { OtherIncome(LocalDate.parse(it.receivedOn.take(10)), it.source, it.amountCents) }
    return (typed + moneyIncome().filter { it.date.year == year }).sortedBy { it.date }
  }

  /** Payment app money that counts as income: whole payments earned or given, and the rest of ones partly paid back. */
  private fun moneyIncome(): List<OtherIncome> = data.repayments.sortedBy { it.id }.mapNotNull { row ->
    val day = BudgetText.date(row.receivedOn) ?: return@mapNotNull null
    val shared = sharesOf(row).sumOf { it.cents }
    when {
      row.status == PaymentAppAnswers.INCOME -> OtherIncome(day, row.payer, row.cents)
      row.status == PaymentAppAnswers.PAID_BACK && row.rest == PaymentAppAnswers.INCOME && row.cents > shared -> OtherIncome(day, row.payer, row.cents - shared)
      else -> null
    }
  }

  /** The year's other income, for the payment app vectors. */
  internal fun otherIncomeFor(year: Int): List<OtherIncome> = otherIncome(year)

  // ---- Payment app money ----

  /** A payment with its shares, in the order they were kept, each with its purchase's name when it's still there. */
  fun repayment(row: RepaymentRow): PaymentAppRepayment {
    val shares = sharesOf(row).map { share ->
      val item = expensesByUid[share.itemUid]
      RepaymentShare(item?.id ?: 0, item?.title, share.cents, share.itemUid)
    }
    return PaymentAppRepayment(row.importKey, row.payer, row.cents, row.note, BudgetText.date(row.receivedOn) ?: EARLIEST_DAY, row.status, shares, row.rest, row.answerId)
  }

  fun repayment(key: String): PaymentAppRepayment? = repaymentsByKey[key]?.let(::repayment)

  /** Waiting payments, oldest first, so they're answered in the order they came. One paid back in part waits for the rest. */
  fun waitingRepayments(): List<PaymentAppRepayment> =
    data.repayments.sortedWith(compareBy<RepaymentRow> { it.receivedOn }.thenBy { it.id }).map(::repayment).filter { it.isWaiting }

  /** Answered ones from the last few weeks, newest first, so an answer can be changed. */
  fun answeredRepayments(today: LocalDate): List<PaymentAppRepayment> {
    val from = today.minusDays(ANSWERED_SHOWN_DAYS).toString()
    return data.repayments.filter { it.receivedOn >= from }.sortedWith(compareByDescending<RepaymentRow> { it.receivedOn }.thenByDescending { it.id })
      .map(::repayment).filter { !it.isWaiting }
  }

  /** A purchase with money still unrepaid: its row, its day, and what's left on it. */
  data class OpenPurchase(val row: ExpenseRow, val day: LocalDate, val leftCents: Long)

  /** Charges with money still unrepaid in a date range, newest first (the PC's Purchases). */
  fun openPurchases(from: LocalDate, through: LocalDate): List<OpenPurchase> = data.expenses.mapNotNull { row ->
    val amount = row.amountCents ?: return@mapNotNull null
    val day = spendDay(row) ?: return@mapNotNull null
    val repaid = repaid(row)
    if (row.canceled || row.oneOff || amount <= repaid || day < from || day > through || !counted(row)) null else OpenPurchase(row, day, amount - repaid)
  }.sortedWith(compareByDescending<OpenPurchase> { it.day }.thenByDescending { it.row.id })

  /**
   * Purchases a waiting payment could have paid back: unrepaid charges from the few weeks before it came, ones what's
   * left of it fits inside first, newest first within that. Ones it already paid back part of aren't offered again.
   */
  fun repaymentCandidates(money: PaymentAppRepayment, limit: Int = CANDIDATES_SHOWN): List<RepaymentCandidate> {
    val shared = money.shares.map { it.itemUid }.toSet()
    return openPurchases(money.receivedOn.minusDays(REPAYMENT_LOOK_BACK_DAYS), money.receivedOn)
      .filter { it.row.uid !in shared }
      .sortedByDescending { it.leftCents >= money.leftCents }
      .take(limit)
      .map { RepaymentCandidate(it.row.id, MerchantName.clean(it.row.title), it.day, it.leftCents) }
  }

  // ---- Reports ----

  fun categoryDetails(month: LocalDate, today: LocalDate): List<CategoryDetail> {
    val last = month.plusMonths(1).minusDays(1)
    val weekStart = BudgetMath.weekStart(today)
    val from = if (weekStart < month) weekStart else month
    val through = if (today > last) today else last
    return BudgetReport.categories(month, today, categories(), spending(from, through))
  }

  fun spendingReview(today: LocalDate): ReportSection = BudgetCoach.review(today, categories(), spending(today.withDayOfMonth(1).minusMonths(3), today))

  fun spendingTip(today: LocalDate): String? = BudgetCoach.tip(today, categories(), spending(today.withDayOfMonth(1).minusMonths(3), today))

  /** Everything the Budget page's sections show. */
  fun budgetReport(today: LocalDate): List<ReportSection> {
    val weekStart = BudgetMath.weekStart(today)
    val monthStart = today.withDayOfMonth(1)
    val from = if (weekStart < monthStart) weekStart else monthStart
    val rows = spending(from, today)
    val schedule = forecastSchedule(today)
    val received = payDeposits()

    // The extras follow the day asked for, and use the time of day only when that day is today.
    val at = if (isToday(today)) now!! else today.atStartOfDay()
    val accounts = currentAccounts(today)
    val transfers = transferStatuses(today)
    return BudgetReport.build(today, categories(), rows, accounts, schedule, received, moneyNumbers()) +
      BudgetReport.extras(at, waitList(), schedule, otherIncome(today.year), received, transfers) +
      TransferCheck.section(transfers, checkingExportThrough(), data.brokerageDeposits.isNotEmpty(), bankTransfers().through)
  }

  private fun isToday(today: LocalDate): Boolean = now != null && now.date == today

  // ---- Savings goal ----

  fun savingsGoal(): SavingsGoal? {
    val cents = BudgetText.parseLong(data.preferences[GOAL_CENTS_KEY])?.takeIf { it > 0 } ?: return null
    val setOn = BudgetText.date(data.preferences[GOAL_SET_ON_KEY]) ?: return null
    val by = BudgetText.date(data.preferences[GOAL_BY_KEY])
    val start = BudgetText.parseLong(data.preferences[GOAL_START_KEY]) ?: 0
    return SavingsGoal(cents, by, setOn, start)
  }

  fun savingsGoalStatus(today: LocalDate): SavingsGoalStatus? =
    savingsGoal()?.let { SavingsPlan.status(it, currentAccounts(today), today, forecastSchedule(today), payDeposits()) }

  fun describeSavingsGoal(today: LocalDate): String =
    savingsGoalStatus(today)?.let { SavingsPlan.describe(it, today) } ?: "There's no savings goal yet. Tell me one, such as \"I want to save \$500 by March\"."

  // ---- Net worth and summary ----

  /** Net worth kept by day, with today's as the PC keeps it when the page is read for today. */
  fun netWorthSnapshots(from: LocalDate, through: LocalDate): List<NetWorthSnapshot> {
    val kept = data.netWorthSnapshots.mapNotNull { row ->
      val day = BudgetText.date(row.day) ?: return@mapNotNull null
      NetWorthSnapshot(day, row.assetsCents, row.owedCents, parts(row.parts))
    }.toMutableList()
    if (now != null) {
      val today = now.date
      val accounts = currentAccounts(today)
      if (accounts.isNotEmpty()) {
        kept.removeAll { it.day == today }
        kept += NetWorthSnapshot.from(today, accounts)
      }
    }
    return kept.filter { it.day >= from && it.day <= through }.sortedBy { it.day }
  }

  private fun parts(json: String): Map<String, Long> =
    runCatching { Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.long } }.getOrDefault(emptyMap())

  fun netWorthByMonth(today: LocalDate): ReportSection =
    NetWorthTrend.byMonth(netWorthSnapshots(today.withDayOfMonth(1).minusMonths(NetWorthTrend.MONTHS_SHOWN.toLong()), today))

  fun monthlySummary(month: LocalDate, today: LocalDate): List<ReportSection> {
    val start = month.withDayOfMonth(1)
    val last = start.plusMonths(1).minusDays(1)
    val before = start.minusMonths(1)
    val income = if (start.year == before.year) otherIncome(start.year) else otherIncome(before.year) + otherIncome(start.year)
    return MonthlySummary.build(start, today, categories(), spending(before, last), payDeposits(), income, netWorthSnapshots(before.minusMonths(1), last))
  }

  // ---- Credit scores ----

  fun creditScoreSection(): ReportSection = ReportSection("CREDIT SCORE NOTES",
    data.creditScores.sortedWith(compareByDescending<CreditScoreRow> { it.onDate }.thenByDescending { it.id }).take(CREDIT_SCORES_SHOWN).map { entry ->
      ReportRow(listOfNotNull(BudgetText.short(LocalDate.parse(entry.onDate.take(10))), entry.source, entry.note).filter { it.isNotEmpty() }.joinToString("  ·  "), entry.score.toString())
    })

  // ---- What's helping ----

  fun spendingOutcomes(today: LocalDate): ReportSection {
    val from = today.withDayOfMonth(1).minusMonths((SpendingOutcomes.MONTHS_BACK + 1).toLong())
    return SpendingOutcomes.build(today, settledWaits(), categories(), spending(from, today), firstUsedOn())
  }

  /** The day Waypoint was first used: the first capture, or with none given, the first purchase written down. */
  private fun firstUsedOn(): LocalDate? = BudgetText.date(data.firstUsedOn) ?: data.expenses.mapNotNull { BudgetText.date(it.createdAt.take(10)) }.minOrNull()

  // ---- Transfers ----

  private fun transferStatuses(today: LocalDate): List<TransferStatus> =
    TransferCheck.check(today, schedule(), scheduleAddedOn(), transferSightings(today.minusDays((TransferCheck.LOOK_BACK_DAYS + 7).toLong())), checkingExportThrough())

  private fun scheduleAddedOn(): Map<Long, LocalDate> = data.schedule.mapNotNull { row -> BudgetText.date(row.addedOn)?.let { row.id to it } }.toMap()

  /** What bank sync on the PC saw leave checking, synced as a preference. */
  private fun bankTransfers(): BankTransfers = BankTransfers.parse(data.preferences[BankTransfers.PREFERENCE_KEY])

  /**
   * Money leaving checking in an export or seen by bank sync on the PC, and brokerage deposits from email. Typed pay
   * and alert stand-ins aren't exports.
   */
  private fun transferSightings(from: LocalDate): List<TransferSighting> {
    val exported = data.checkingActivity.sortedBy { it.id }.mapNotNull { row ->
      val day = BudgetText.date(row.postedOn) ?: return@mapNotNull null
      if (row.cents < 0 && day >= from && isExport(row.importKey)) TransferSighting(day, -row.cents, row.description, false) else null
    }
    val emails = data.brokerageDeposits.sortedBy { it.id }.mapNotNull { row ->
      val day = BudgetText.date(row.receivedOn) ?: return@mapNotNull null
      if (day >= from) TransferSighting(day, row.cents, "${TransferCheck.brokerageName} deposit", true) else null
    }
    return exported + emails + bankTransfers().sightings.filter { it.date >= from && it.cents > 0 }
  }

  /** The last day an imported checking export covers, or null if none was ever imported. */
  internal fun checkingExportThrough(): LocalDate? = data.checkingActivity.filter { isExport(it.importKey) }.mapNotNull { BudgetText.date(it.postedOn) }.maxOrNull()

  /** SQL's NOT LIKE 'typed|%' AND NOT LIKE 'alert|%', which ignore case. */
  private fun isExport(importKey: String): Boolean = !importKey.startsWith("typed|", ignoreCase = true) && !importKey.startsWith("alert|", ignoreCase = true)

  internal fun cadence(item: ScheduledItem): String = when {
    item.pattern == PayPattern.Weekly -> "every week"
    item.pattern == PayPattern.Biweekly -> "every other week"
    item.pattern == PayPattern.Once -> "once"
    item.days.isEmpty() -> "every month"
    else -> "on the ${item.days.joinToString(" and ") { BudgetText.ordinal(it) }} of each month"
  }

  companion object {
    const val MONTHLY_BUDGET_KEY = "monthly_budget_cents"
    const val HOURLY_RATE_KEY = "hourly_rate"
    const val WAIT_HOURS_KEY = "wait_hours"
    const val GOAL_CENTS_KEY = "savings_goal_cents"
    const val GOAL_BY_KEY = "savings_goal_by"
    const val GOAL_SET_ON_KEY = "savings_goal_set_on"
    const val GOAL_START_KEY = "savings_goal_start_cents"
    const val CREDIT_SCORES_SHOWN = 6

    /** Answered payment app money stays on the Budget page this long, so an answer can be changed. */
    const val ANSWERED_SHOWN_DAYS = 30L

    /** How far back from a payment the purchases it could have paid back go. */
    const val REPAYMENT_LOOK_BACK_DAYS = 21L

    /** How many purchases a payment's question offers. */
    const val CANDIDATES_SHOWN = 5

    /** How many days apart a brokerage deposit email and its checking row can be and still be one transfer. */
    const val CUSHION_MATCH_DAYS = TransferCheck.CUSHION_MATCH_DAYS

    /** What Until payday says before there's a schedule. It points at +, which works with AI off too. */
    const val NO_PAY_SCHEDULE = "No pay schedule yet. Add one with + and Pay schedule on Budget."

    /** The kinds To do lists as open, for the forecast. Purchases, shopping and notes aren't to-dos, on the PC either. */
    val OPEN_KINDS = listOf("Task", "Reminder", "Deadline", "Exam", "Event")
  }
}
