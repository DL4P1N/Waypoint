package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.budget.GroceryPurchases
import io.github.dl4p1n.waypoint.core.budget.RestaurantPurchases
import io.github.dl4p1n.waypoint.core.crypto.Sha256
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** What an import did. [unreadable] counts the rows that had no date or amount that could be read. */
data class ImportResult(val added: Int, val skipped: Int, val waitsResolved: Int = 0, val unreadable: Int = 0, val questions: Int = 0)

/**
 * Bank file imports, ported from the PC's WaypointDatabase.ImportStatement, ImportChecking, ImportTransactions,
 * AddCardPayments, the checking stand-ins, ConfirmDeposits and the import matches (WaypointDatabase.Budget.cs, .Files.cs,
 * .Pay.cs and .ImportMatches.cs), done over [BudgetData] instead of SQL with the same keys, filters and order. Each
 * file is read and applied to the budget as it stands after the files before it, as the PC's one write per file
 * leaves it, and [writes] collects what to store. Every key is made as the PC makes it, so the same file imported on
 * both devices gives the same rows, which sync joins by their import keys.
 *
 * [now] is local wall time, kept as a purchase's created_at. [today] is only for a date in a file with no year, and for
 * telling dates still to come. [monthFirstRegion] says whether the phone's region writes the month first in a date, as
 * the US does. Then nothing is asked about a file's dates.
 */
class StatementImport(
  data: BudgetData,
  private val today: LocalDate,
  private val now: LocalDateTime,
  private val zone: TimeZone = TimeZone.currentSystemDefault(),
  private val newUid: () -> String = ::randomUid,
  private val monthFirstRegion: Boolean = true,
) {
  private val book = BudgetBook(data, zone, null)
  private val expenses = data.expenses.sortedBy { it.id }.toMutableList()
  private val keys = expenses.mapNotNull { it.importKey }.toMutableSet()
  private val matches = data.importMatches.toMutableList()
  private val checking = data.checkingActivity.sortedBy { it.id }.toMutableList()
  private val payments = data.cardPayments.sortedBy { it.id }.toMutableList()
  private val deposits = data.payDeposits.toMutableList()
  private val repayments = data.repayments.sortedBy { it.id }.toMutableList()
  private val dateOrders = data.preferences.filterKeys { it.startsWith(DateOrders.PREFIX) }.toMutableMap()
  private var readDays = data.preferences[READ_DAYS_KEY].orEmpty().split(',').filter { it.isNotEmpty() }
  private val waits = data.waitList.filter { it.decision == null }.sortedBy { it.addedAt }.toMutableList()
  private val categories = data.categories
  private val rules = data.merchantRules
  private val checkingBalance = book.accounts().firstOrNull { it.kind == AccountKind.Checking }
  private var nextId = (expenses.maxOfOrNull { it.id } ?: 0) + 1

  /** What the imports so far say to store, in order. */
  val writes = mutableListOf<BudgetWrite>()

  private val profiles: StatementProfiles get() = BankProfiles.current.statements

  /**
   * Imports a card or checking export, skipping anything already counted. Throws [StatementProblem] for a file it can't
   * read, [DateOrderUnclear] for one whose dates read both ways, until [order] says what the person answered, and
   * [MinusUnclear] for a card file that doesn't show whether its amounts are purchases or refunds, until [minus] does.
   * [before] is the file's text as it read before files that aren't UTF-8 were told apart, when that differs
   * ([BankFile.before]).
   */
  fun importStatement(csv: String, order: DateOrder? = null, minus: MinusIs? = null, before: String? = null): ImportResult {
    // A spreadsheet, or UTF-16 with no byte order mark. Its numbers could be cut short where a NUL falls.
    if ('\u0000' in csv) throw StatementProblem(StatementText.NOT_TEXT)

    // A date with no year is read as of the day its file was first imported, so the same file imported again after New
    // Year gives the same dates, and nothing in it is counted twice. The day is kept by the file's text, and found by
    // how the text read before as well.
    fun hash(text: String) = Sha256.digest(text.encodeToByteArray()).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    val yearless = if (StatementCsv.hasYearlessDates(csv, today)) hash(csv) else null
    val first = yearless?.let { own ->
      readDays.firstOrNull { it.startsWith("$own:") } ?: before?.let { was -> hash(was).let { old -> readDays.firstOrNull { it.startsWith("$old:") } } }
    }
    val readOn = first?.let { LocalDate.parse(it.substringAfter(':')) } ?: today
    val result = importOn(csv, readOn, order, minus, before)
    if (yearless != null && (first == null || !first.startsWith("$yearless:"))) {
      readDays = (readDays + "$yearless:$readOn").takeLast(READ_DAYS_KEPT)
      writes += BudgetWrite.SetPreference(READ_DAYS_KEY, readDays.joinToString(","))
    }
    return result
  }

  /**
   * Reads the file with what's known about its account's dates, and remembers what it showed for the next one. The
   * account is the bank profile's for a file of this shape: which card it's filed under can hang on its dates.
   */
  private fun <T> dated(key: String, account: String, order: DateOrder?, read: (DateOrderKnown) -> T): T {
    val remembered = DateOrders.read(dateOrders[key])
    val known = DateOrderKnown(remembered, monthFirstRegion, order)
    val found =
      try {
        read(known)
      } catch (unclear: DateOrderUnclear) {
        unclear.account = account
        throw unclear
      }
    val settled = known.settled
    if (settled != null && settled != remembered) {
      dateOrders[key] = DateOrders.write(settled)
      writes += BudgetWrite.SetPreference(key, DateOrders.write(settled))
    }
    return found
  }

  private fun importOn(csv: String, today: LocalDate, order: DateOrder?, minus: MinusIs?, before: String?): ImportResult {
    // The payment app's own export only brings money that came in, to ask what each was.
    if (PaymentAppExports.isExport(csv)) {
      val (money, unreadable) = dated(DateOrders.PAYMENT_APP_KEY, profiles.paymentAppName, order) { PaymentAppExports.read(csv, today, it) }
      val asked = money.count(::addPaymentAppMoney)
      return ImportResult(0, money.size - asked, unreadable = unreadable, questions = asked)
    }
    if (CheckingExports.isChecking(csv)) {
      val (rows, unreadable) = dated(DateOrders.CHECKING_KEY, profiles.checkingName, order) { CheckingExports.read(csv, today, it, before) }
      return importChecking(rows).copy(unreadable = unreadable)
    }
    val rewards = CardExports.isTypeColumnExport(csv)
    val profileCard = if (rewards) profiles.rewardsCard.name else profiles.card.name
    val export = dated(if (rewards) DateOrders.REWARDS_CARD_KEY else DateOrders.CARD_KEY, profileCard, order) { readCard(csv, today, it, minus, before, profileCard) }
    val account = cardOf(profileCard, export.purchases)
    val result = importTransactions(account, export.purchases, profileCard)
    addCardPayments(account, export.payments)
    // Under the profile's name, which is what a checking export calls the card it paid.
    addExportPaymentStandIns(profileCard, export.payments)
    return result.copy(unreadable = export.unreadable)
  }

  /**
   * A card file's rows. When nothing in it shows whether its amounts are purchases or refunds, what's kept from earlier
   * card files can: purchases of this file already kept read one way, and none read the other. Only money spent counts,
   * since money back kept before could be a purchase that was read the wrong way round then. Otherwise it asks by
   * throwing.
   */
  private fun readCard(csv: String, today: LocalDate, known: DateOrderKnown, minus: MinusIs?, before: String?, profileCard: String): CardExport {
    try {
      return CardExports.read(csv, today, known, minus, before)
    } catch (unclear: MinusUnclear) {
      if (minus != null) throw unclear
      // A file the person filed under another card is kept under that card's name.
      val kept = expenses.filter { it.importKey != null && it.account != null && it.dueDate != null && it.amountCents != null }
      val keptKeys = kept.map { it.importKey!! }.toSet()
      val accounts = (kept.map { it.account!! } + profileCard).distinct()
      fun countKept(export: CardExport) = accounts.maxOf { account ->
        export.purchases.zip(importKeys(account, export.purchases)).count { (row, found) ->
          row.amountCents > 0 && (found.key in keptKeys || (row.old?.cents == row.amountCents && found.oldKey != null && found.oldKey in keptKeys))
        }
      }
      val asPurchases = CardExports.read(csv, today, known, MinusIs.Purchases, before)
      val asRefunds = CardExports.read(csv, today, known, MinusIs.Refunds, before)
      val purchases = countKept(asPurchases)
      val refunds = countKept(asRefunds)
      if ((purchases > 0) == (refunds > 0)) throw unclear
      return if (purchases > 0) asPurchases else asRefunds
    }
  }

  /** The card a card file is for, by what's already kept ([CardFile]). Throws [StatementProblem] when it isn't certain. */
  private fun cardOf(profileCard: String, purchases: List<ImportedTransaction>): String {
    val kept = expenses.filter { it.importKey != null && it.account != null && it.dueDate != null && it.amountCents != null }
    val accounts = book.accounts()
    fun isCard(name: String) = name != profiles.checkingName && accounts.firstOrNull { it.name == name }.let { it == null || it.kind == AccountKind.Card }
    val linked = kept.filter { it.importKey!!.startsWith(BANK_KEY_PREFIX) }.map { it.account!! }.distinct().filter(::isCard)
    // A row kept under the key it had before is known by that one.
    val known = kept.map { it.importKey!! }.toSet()
    val fileKeys = importKeys(profileCard, purchases).map { if (it.oldKey != null && it.key !in known && it.oldKey in known) it.oldKey else it.key }
    CardFile.of(profileCard, purchases, fileKeys, kept, linked)?.let { return it }
    val cards = linked + accounts.filter { it.kind == AccountKind.Card }.map { it.name } + kept.filter { it.account == profileCard }.map { it.account!! }
    throw CardFile.unclear(cards.distinct().sorted())
  }

  // ---- Checking ----

  /** A checking export: its rows, its card payments, its purchases, and the paychecks it shows. */
  private fun importChecking(rows: List<CheckingRow>): ImportResult {
    // A row kept before under how it read then is this row, already counted. It stays as it was kept, and brings no
    // payment, purchase or paycheck now.
    val keptBefore = keptBefore(rows)
    val fresh = rows.filterIndexed { at, _ -> at !in keptBefore }
    val planned = planDeposits(fresh)

    val repeats = HashMap<String, Int>()
    val spending = ArrayList<ImportedTransaction>()
    var repeatsKept = 0
    var questions = 0
    for ((at, row) in rows.withIndex()) {
      val key = "${row.date}|${row.description}|${row.cents}"
      val count = (repeats[key] ?: 0) + 1
      repeats[key] = count
      if (at in keptBefore) {
        if (row.kind == CheckingKind.Spending) repeatsKept++
        continue
      }
      val isNew = addChecking(CheckingActivityRow("$key|$count", row.date.toString(), row.description, row.cents))

      // The first of like rows has no number in its key, as before they were told apart. A later one already in
      // checking was imported then, so it isn't added now.
      if (row.kind == CheckingKind.Spending) {
        if (count == 1 || isNew) {
          spending += ImportedTransaction(row.date, CheckingExports.purchaseTitle(row.description), -row.cents, "$CHECKING_KEY_PREFIX$key${if (count == 1) "" else "|$count"}")
        } else repeatsKept++
      }
      if (!isNew) continue

      // Money in from the payment app is asked about on the Budget page. Only a row new to checking asks.
      if (profiles.isPaymentAppMoney(row.description, row.cents) &&
        addPaymentAppMoney(PaymentAppRepayment("$CHECKING_KEY_PREFIX$key|$count", profiles.paymentAppName, row.cents, null, row.date))
      ) questions++

      // A new real row for money an email or a card export already took out of checking replaces its stand-in.
      if (row.kind == CheckingKind.CardPayment && row.card != null) {
        removeStandIn(cardStandIn(row.card), row.date, row.cents, PAYMENT_MATCH_DAYS)
      } else if (profiles.isBrokerageDeposit(row.description)) {
        removeStandIn(DEPOSIT_STAND_IN, row.date, row.cents, CUSHION_MATCH_DAYS)
      }
    }

    for ((card, cardRows) in fresh.filter { it.kind == CheckingKind.CardPayment }.groupBy { it.card!! }) {
      addCardPayments(card, cardRows.map { ImportedTransaction(it.date, it.description, -it.cents) })
    }

    val result = importTransactions(profiles.checkingName, spending)
    confirmDeposits(planned)
    return result.copy(skipped = result.skipped + repeatsKept, questions = questions)
  }

  /**
   * Which of a checking file's rows, by where they are in it, are kept already under the key they had when the file
   * read differently ([OldRead]). That key is numbered as the file's rows were then, among the rows that read alike.
   */
  private fun keptBefore(rows: List<CheckingRow>): Set<Int> {
    if (rows.all { it.old == null }) return emptySet()
    val kept = checking.map { it.importKey }.toSet()
    val repeats = HashMap<String, Int>()
    val found = HashSet<Int>()
    for ((at, row) in rows.withIndex()) {
      val was = row.old ?: OldRead(row.date, row.description, row.cents)
      val key = "${was.date}|${was.description}|${was.cents}"
      val count = (repeats[key] ?: 0) + 1
      repeats[key] = count
      if (row.old != null && "$key|$count" in kept) found += at
    }
    return found
  }

  /**
   * Keeps one payment to ask about, unless it's already kept (AddPaymentAppMoney): the same key, or a read another
   * payment already took as its other read (also_key). A checking export row or a bank sync row is also the same money
   * as a payment read the other way, the same amount within a couple of days, that has no other read yet: that payment
   * takes it (the nearest day, then the first kept), so it's asked once. One that already has its other read is another
   * payment's, so a second like payment is always asked about, never dropped. True when it's new.
   */
  private fun addPaymentAppMoney(money: PaymentAppRepayment): Boolean {
    if (repayments.any { it.importKey == money.key || it.alsoKey == money.key }) return false
    val other = when {
      money.key.startsWith(CHECKING_KEY_PREFIX) -> BANK_KEY_PREFIX
      money.key.startsWith(BANK_KEY_PREFIX) -> CHECKING_KEY_PREFIX
      else -> null
    }
    if (other != null) {
      val (from, through) = window(money.receivedOn, SAME_MONEY_DAYS)
      val taker = repayments
        .filter { it.importKey.startsWith(other) && it.cents == money.cents && it.alsoKey == null && it.receivedOn.take(10) in from..through }
        .minWithOrNull(compareBy<RepaymentRow> { abs(LocalDate.parse(it.receivedOn.take(10)).toEpochDay() - money.receivedOn.toEpochDay()) }.thenBy { it.id })
      if (taker != null) {
        repayments[repayments.indexOf(taker)] = taker.copy(alsoKey = money.key)
        writes += BudgetWrite.SetRepaymentAlsoKey(taker.importKey, money.key)
        return false
      }
    }
    // The money itself, so the same payment read two ways joins when it syncs: for a bank row, its day and amount and
    // how many such payments are kept already, so a checking file here and bank sync on the PC give the same one.
    val sameMoney = if (other == null) money.key else {
      val start = "$SAME_MONEY_PREFIX${money.receivedOn}|${money.cents}|"
      "$start${repayments.count { it.sameMoney?.startsWith(start) == true } + 1}"
    }
    val row = RepaymentRow(
      money.key, money.payer, money.cents, money.note, money.receivedOn.toString(), PaymentAppAnswers.WAITING, null, (repayments.maxOfOrNull { it.id } ?: 0) + 1,
      sameMoney = sameMoney,
    )
    repayments += row
    writes += BudgetWrite.AddRepayment(row)
    return true
  }

  /** INSERT OR IGNORE into checking_activity. False when the key was there already. */
  private fun addChecking(row: CheckingActivityRow): Boolean {
    if (checking.any { it.importKey == row.importKey }) return false
    checking += row.copy(id = (checking.maxOfOrNull { it.id } ?: 0) + 1)
    writes += BudgetWrite.AddCheckingActivity(row)
    return true
  }

  private fun cardStandIn(account: String): String = "$STAND_IN_PREFIX$account|"

  /** The payments in a card's own export that came out of checking, so checking can stand them in too. */
  private fun addExportPaymentStandIns(account: String, exported: List<ImportedTransaction>) {
    val repeats = HashMap<String, Int>()
    for (payment in exported.filter { !CardExports.isCardCredit(it.description) }) {
      val key = "export|${payment.date}|${payment.description}|${payment.amountCents}"
      val count = (repeats[key] ?: 0) + 1
      repeats[key] = count
      addStandIn(cardStandIn(account), "$key|$count", payment.date, payment.description, -payment.amountCents, PAYMENT_MATCH_DAYS, count)
    }
  }

  /**
   * Takes money out of checking for something a card export showed before checking's own export did. It's only added
   * after the day checking's balance was set, and only when checking doesn't already have it: an exported row of the
   * same amount a few days either side that reads like this kind of payment, or a stand-in under the same prefix.
   */
  private fun addStandIn(prefix: String, key: String, date: LocalDate, description: String, cents: Long, matchDays: Int, occurrence: Int) {
    val balance = checkingBalance ?: return
    if (date <= balance.updatedOn) return
    val wording = (if (prefix == DEPOSIT_STAND_IN) profiles.brokerageCheckingDescriptors else profiles.cards.firstOrNull { cardStandIn(it.name) == prefix }?.paymentDescriptors ?: emptyList())
      .filter { it.trim().isNotEmpty() }
    val full = "$prefix$key"
    val seen = window(date, matchDays).let { (from, through) ->
      checking.count { row ->
        row.cents == cents && row.postedOn in from..through && row.importKey != full &&
          ((!row.importKey.startsWith(STAND_IN_PREFIX) && (wording.isEmpty() || wording.any { sqlInstr(row.description, it) })) || row.importKey.startsWith(prefix))
      }
    }
    if (seen >= occurrence) return
    addChecking(CheckingActivityRow(full, date.toString(), description, cents))
  }

  /** Takes away the stand-in under this prefix nearest an exported checking row, if there is one. */
  private fun removeStandIn(prefix: String, date: LocalDate, cents: Long, matchDays: Int) {
    val (from, through) = window(date, matchDays)
    val nearest = checking.filter { it.cents == cents && it.postedOn in from..through && it.importKey.startsWith(prefix) }
      .minByOrNull { abs(LocalDate.parse(it.postedOn.take(10)).toEpochDay() - date.toEpochDay()) } ?: return
    checking.removeAll { it.importKey == nearest.importKey }
    writes += BudgetWrite.DeleteCheckingActivity(nearest.importKey)
  }

  // ---- Card payments ----

  /** Records card payments. The same payment seen twice, even from two exports a few days apart, adds nothing. */
  private fun addCardPayments(account: String, paid: List<ImportedTransaction>) {
    val repeats = HashMap<String, Int>()
    for (payment in paid) {
      val base = "$account|${payment.date}|${payment.description}|${payment.amountCents}"
      val count = (repeats[base] ?: 0) + 1
      repeats[base] = count
      val key = "$base|$count"
      val (from, through) = window(payment.date, PAYMENT_MATCH_DAYS)
      val sameFile = "$base|%"
      val seen = payments.any {
        it.account == account && it.importKey != key && it.cents == payment.amountCents && it.paidOn in from..through && !sqlLike(it.importKey, sameFile)
      }
      if (seen || payments.any { it.importKey == key }) continue
      val row = CardPaymentRow(key, account, payment.date.toString(), payment.amountCents)
      payments += row
      writes += BudgetWrite.AddCardPayment(row)
    }
  }

  // ---- Purchases ----

  /**
   * Adds purchases as finished expenses. The same purchase twice adds nothing. One already counted another way gets a
   * match instead of counting again, merchant matches first. [fileCard] is the bank profile's name for the card a file
   * is for, which starts its keys whichever card it's filed under.
   */
  private fun importTransactions(account: String, transactions: List<ImportedTransaction>, fileCard: String = account): ImportResult {
    var added = 0
    var skipped = 0
    var waitsResolved = 0
    val keyed = transactions.zip(importKeys(fileCard, transactions))
    val left = ArrayList<Pair<ImportedTransaction, ExpenseRow>>()
    for ((row, found) in keyed) {
      val importKey = found.key
      // Kept before under the key it had then, it's the same purchase, already counted.
      if (importKey in keys || (found.oldKey != null && found.oldKey in keys)) {
        skipped++
        continue
      }
      val stored = insertImported(account, row, importKey)
      if (absorb(account, row, stored, merchantOnly = true)) {
        skipped++
        continue
      }
      left += row to stored
    }

    for ((row, stored) in left) {
      if (absorb(account, row, stored, merchantOnly = false)) {
        skipped++
        continue
      }
      added++
      // A parked purchase isn't spending yet, so this settles the wait without adding a second expense.
      matchWait(row)?.let { parked ->
        writes += BudgetWrite.SetWaitDecision(parked.id, BudgetOps.BOUGHT)
        waits.remove(parked)
        waitsResolved++
      }
    }
    return ImportResult(added, skipped, waitsResolved)
  }

  /** A row's key, and the one it had when its file's row read differently. */
  private class RowKey(val key: String, val oldKey: String?)

  /**
   * The key of each row: its own, or one made from its card and fields, with like rows numbered. The old key is the one
   * it had when its file's row read differently ([OldRead]), numbered among the rows that read alike then.
   */
  private fun importKeys(account: String, transactions: List<ImportedTransaction>): List<RowKey> {
    val repeats = HashMap<String, Int>()
    val oldRepeats = HashMap<String, Int>()
    return transactions.map { row ->
      val key = "$account|${row.date}|${row.description}|${row.amountCents}"
      val count = (repeats[key] ?: 0) + 1
      repeats[key] = count
      val was = row.old ?: OldRead(row.date, row.description, row.amountCents)
      val oldKey = "$account|${was.date}|${was.description}|${was.cents}"
      val oldCount = (oldRepeats[oldKey] ?: 0) + 1
      oldRepeats[oldKey] = oldCount
      if (row.key != null) RowKey(row.key, null) else RowKey("$key|$count", if (row.old == null) null else "$oldKey|$oldCount")
    }
  }

  private fun insertImported(account: String, row: ImportedTransaction, importKey: String): ExpenseRow {
    // A bank's category only counts if a category here goes by it, or the purchase would sit outside every cap.
    val suggested = (row.suggestedCategories ?: emptyList()).firstNotNullOfOrNull(::findCategoryName)
    val category = matchCategory(row.description) ?: suggested ?: fallback(row)
    val stored = ExpenseRow(
      id = nextId++, title = row.description, dueDate = row.date.toString(), amountCents = row.amountCents, category = category,
      importKey = importKey, account = account, createdAt = BudgetOps.wallTime(now), uid = newUid(),
    )
    expenses += stored
    keys += importKey
    writes += BudgetWrite.ImportExpense(stored)
    return stored
  }

  /**
   * Matches a stored imported row to a purchase already counted: first an older row on the same account from another
   * source (an alert email, a CSV row or bank sync), then a typed purchase. One whose merchant name matches is picked
   * first, then the nearest date, then the oldest.
   */
  private fun absorb(account: String, row: ImportedTransaction, own: ExpenseRow, merchantOnly: Boolean): Boolean {
    val source = sourceOf(own.importKey!!)
    val (alertFrom, alertThrough) = window(row.date, ALERT_MATCH_DAYS)
    val imported = expenses.filter { found ->
      !found.canceled && found.importKey != null && found.account == account && found.id < own.id && found.amountCents == row.amountCents &&
        found.dueDate != null && found.dueDate in alertFrom..alertThrough && matches.none { it.importKey == found.importKey && !it.typed }
    }.filter { found ->
      sourceOf(found.importKey!!) != source && matches.filter { it.itemUid == found.uid }.all { sourceOf(it.importKey) != source }
    }.map { Candidate(it, LocalDate.parse(it.dueDate!!.take(10))) }

    val (typedFrom, typedThrough) = window(row.date, IMPORT_MATCH_DAYS)
    val typed = expenses.filter { found ->
      found.importKey == null && !found.canceled && found.amountCents == row.amountCents && found.id != own.id && found.account == null &&
        spendDay(found).let { it != null && it in typedFrom..typedThrough } && matches.none { it.itemUid == found.uid }
    }.map { Candidate(it, LocalDate.parse(spendDay(it)!!.take(10))) }

    for ((candidates, isTyped) in listOf(imported to false, typed to true)) {
      val best = candidates
        .filter { !merchantOnly || CardFile.sameMerchant(it.row.title, row.description) }
        .sortedWith(compareByDescending<Candidate> { CardFile.sameMerchant(it.row.title, row.description) }.thenBy { abs(it.date.toEpochDay() - row.date.toEpochDay()) }.thenBy { it.row.id })
        .firstOrNull() ?: continue
      val match = ImportMatchRow(own.importKey, best.row.uid, isTyped)
      matches += match
      writes += BudgetWrite.AddImportMatch(match)
      return true
    }
    return false
  }

  private data class Candidate(val row: ExpenseRow, val date: LocalDate)

  /** The PC's SpendDay: the purchase's date, or the day it was written down. */
  private fun spendDay(row: ExpenseRow): String? = row.dueDate ?: row.createdAt.take(10)

  private fun sourceOf(key: String): Int = when {
    key.startsWith(BANK_KEY_PREFIX) -> SOURCE_BANK
    CardFile.isFileKey(key) -> SOURCE_FILE
    else -> SOURCE_ALERT
  }

  /** The one parked purchase this imported row clearly is, or null (WaitItem.MatchImport). */
  private fun matchWait(row: ImportedTransaction): WaitRow? {
    val found = waits.filter { item ->
      val parked = LocalDate.parse(item.addedAt.take(10))
      Decimal.of(row.amountCents) >= Decimal.of(item.priceCents).multiply(Decimal.parse("0.9")) &&
        Decimal.of(row.amountCents) <= Decimal.of(item.priceCents).multiply(Decimal.parse("1.15")) &&
        row.date >= parked && row.date <= parked.plusDays(WAIT_MATCH_DAYS) &&
        SearchWords.words(item.description).any { row.description.contains(it, ignoreCase = true) }
    }
    return found.singleOrNull()
  }

  // ---- Categories ----

  private fun findCategoryName(name: String): String? = categories.firstOrNull { sqlLower(it.name) == sqlLower(name.trim()) }?.name

  /** The merchant rule that covers a title, the longest first. */
  private fun matchCategory(title: String): String? {
    val lower = BudgetText.fold(title)
    return rules.filter { MerchantName.ruleCovers(lower, it.match) }.maxByOrNull { it.match.length }?.category
  }

  /**
   * For a purchase no rule or bank category placed. Eating out goes in a food category if there is one, and is
   * otherwise left uncategorized. A grocery store goes in a groceries category if there is one. Anything else goes in
   * Buffer.
   */
  private fun fallback(row: ImportedTransaction): String {
    val eatingOut = row.restaurant || (row.suggestedCategories == null && RestaurantPurchases.looksLikeRestaurant(row.description))
    val grocery = !row.restaurant && GroceryPurchases.looksLikeGrocery(row.description)
    if (!eatingOut && !grocery) return BudgetMath.DEFAULT_CATEGORY
    val names = categories.map { it.name }.sorted()
    return if (eatingOut) RestaurantPurchases.foodCategory(names) ?: BudgetMath.UNCATEGORIZED else GroceryPurchases.groceryCategory(names) ?: BudgetMath.DEFAULT_CATEGORY
  }

  // ---- Paychecks ----

  /** The expected pay a deposit fits. [near] is set when its amount is close, and not only plausible. */
  private class PayMatch(val item: ScheduledItem, val due: LocalDate, val near: Boolean)

  /**
   * The deposits in an export, oldest first, each with the expected pay it fits best: one whose amount it's close to
   * before one it's only plausibly the pay of ([BudgetMath.expectedAbout]), then the nearest in days.
   */
  private fun planDeposits(rows: List<CheckingRow>): List<Pair<CheckingRow, PayMatch?>> {
    val found = rows.filter { it.kind == CheckingKind.Other && it.cents > 0 && !isNotPay(it.description) }.sortedBy { it.date }
    if (found.isEmpty()) return emptyList()
    val schedule = book.schedule()
    return found.map { row ->
      row to incomeNear(schedule, row.date)
        .mapNotNull { item ->
          BudgetMath.expectedNear(item, row.date, row.cents)?.let { PayMatch(item, it, true) }
            ?: BudgetMath.expectedAbout(item, row.date, row.cents)?.let { PayMatch(item, it, false) }
        }
        .sortedWith(compareBy<PayMatch> { if (it.near) 0 else 1 }.thenBy { abs(it.due.toEpochDay() - row.date.toEpochDay()) })
        .firstOrNull()
    }
  }

  /** Transfers and investment moves can look like a paycheck, so they never confirm one. */
  private fun isNotPay(description: String): Boolean =
    description.contains("TRANSFER", ignoreCase = true) || profiles.paymentAppMentions(description) || profiles.isBrokerageDeposit(description)

  private fun incomeNear(schedule: List<ScheduledItem>, day: LocalDate): List<ScheduledItem> {
    val main = book.mainPaycheck(schedule)
    val rate = book.hourlyRate()
    val numbers = book.moneyNumbers()
    return schedule.filter { it.amountCents > 0 }.map { item ->
      if (main != null && item.id == main.id && rate != null) PayEstimate.withEstimates(item, day.minusDays(BudgetMath.PAY_MATCH_DAYS.toLong()), BudgetMath.PAY_MATCH_DAYS * 2, rate, numbers, book::shifts) else item
    }
  }

  /**
   * Ties real deposits to what was expected, so the forecast doesn't count them again. A typed paycheck goes to the
   * deposit nearest its amount, whatever the dates' order, so another deposit a day earlier can't take its place. A
   * payday goes to the deposit that fits it best: one close to its amount first, then the plausible one nearest it.
   * One that was only plausible gives the payday up to a close one that comes later, so a refund that came first
   * doesn't stay on record as the paycheck.
   */
  private fun confirmDeposits(planned: List<Pair<CheckingRow, PayMatch?>>) {
    val typedFor = planned.map { findTyped(it.first) }
    val nearest = mutableMapOf<String, Int>()
    for (index in planned.indices) {
      val found = typedFor[index] ?: continue
      val best = nearest[found.typedKey!!]
      if (best == null || abs(planned[index].first.cents - found.cents) < abs(planned[best].first.cents - found.cents)) nearest[found.typedKey] = index
    }
    // The typed ones first, so a deposit that lost one to a nearer amount can't be written over it as the same payday.
    // Then the ones close to what was expected, and last the ones that are only plausible, nearest the amount first.
    fun plausible(index: Int): PayMatch? = planned[index].second?.takeIf { index !in nearest.values && !it.near }
    val order = planned.indices.sortedWith(
      compareBy<Int> { if (it in nearest.values) 0 else if (plausible(it) == null) 1 else 2 }
        .thenBy { index -> plausible(index)?.let { abs(planned[index].first.cents - it.item.amountOn(it.due)) } ?: 0L }
    )
    for (index in order) {
      val (row, expected) = planned[index]
      val typed = typedFor[index]?.takeIf { nearest[it.typedKey] == index }
      val label: String
      val due: String
      val key: String?
      if (typed != null) {
        label = typed.label
        due = typed.dueOn
        key = typed.typedKey
      } else {
        if (expected == null) continue
        label = expected.item.label
        due = expected.due.toString()
        // A payday that has its real deposit keeps it, unless that one was only plausible and this one is close.
        val known = deposits.firstOrNull { it.label == label && it.dueOn == due && it.typedKey == null }
        if (known != null && !(expected.near && !BudgetMath.nearPay(expected.item, expected.due, known.cents))) continue
        // The payday may hold a typed paycheck this deposit did not find by its own date: typed just before the payday
        // and deposited just after, each is near the payday and too far from the other. It is that payday's paycheck
        // all the same, so its typed stand-in leaves checking as the real one is kept (the PC's ConfirmDeposits).
        key = deposits.firstOrNull { it.label == label && it.dueOn == due }?.typedKey
      }
      if (key != null) {
        // Except one typed on the day the balance was set, after it was set, and deposited that same day: the typed row
        // is what counts it, as the real row of that day is taken to be in the balance already. So it stays in the real
        // one's place, with the real amount, until the balance is set again.
        val at = checking.indexOfFirst { it.importKey == key }
        if (at >= 0 && typedSinceBalance(checking[at], row.date)) {
          checking[at] = checking[at].copy(cents = row.cents)
          writes += BudgetWrite.SetCheckingCents(key, row.cents)
        } else if (at >= 0) {
          checking.removeAll { it.importKey == key }
          writes += BudgetWrite.DeleteCheckingActivity(key)
        }
      }
      val deposit = PayDepositRow(label, due, row.date.toString(), row.cents, null)
      deposits.removeAll { it.label == label && it.dueOn == due }
      deposits += deposit
      writes += BudgetWrite.RecordDeposit(deposit)
    }
  }

  /** Whether a typed paycheck's row is of [day], the day checking's balance was set, and was typed after that moment. */
  private fun typedSinceBalance(row: CheckingActivityRow, day: LocalDate): Boolean {
    val balance = checkingBalance ?: return false
    val setAt = balance.setAt?.wallTimeIn(zone) ?: return false
    if (setAt.date != balance.updatedOn || day != balance.updatedOn || BudgetText.date(row.postedOn) != day) return false
    return BudgetMath.typedPayAt(row.description)?.let { it > setAt } == true
  }

  /**
   * A typed paycheck this deposit is the real version of. Typed amounts are rough, so only a very different one rules
   * it out: a deposit from a quarter of what was typed to double it is that paycheck, as the person said one came. A
   * smaller one could be a refund.
   */
  private fun findTyped(row: CheckingRow): PayDepositRow? {
    val (from, through) = window(row.date, BudgetMath.PAY_MATCH_DAYS)
    val ratio = BudgetMath.TYPED_PAY_RATIO.toLong()
    val floor = BudgetMath.TYPED_PAY_FLOOR.toLong()
    return deposits.filter { it.typedKey != null && it.receivedOn in from..through && it.cents >= row.cents / ratio && it.cents <= row.cents * floor }
      .sortedWith(compareBy<PayDepositRow> { abs(it.cents - row.cents) }.thenBy { it.receivedOn }).firstOrNull()
  }

  // ---- SQL as the PC's reads it ----

  private fun window(date: LocalDate, days: Int): Pair<String, String> = date.minusDays(days.toLong()).toString() to date.plusDays(days.toLong()).toString()

  /** SQLite's lower(): only A to Z change. */
  private fun sqlLower(text: String): String = buildString(text.length) { for (c in text) append(if (c in 'A'..'Z') c + 32 else c) }

  /** SQLite's instr(upper(text), upper(word)) > 0, where upper() changes only a to z. */
  private fun sqlInstr(text: String, word: String): Boolean = sqlUpper(text).contains(sqlUpper(word))

  private fun sqlUpper(text: String): String = buildString(text.length) { for (c in text) append(if (c in 'a'..'z') c - 32 else c) }

  /** SQLite's LIKE: % is any run, _ any one character, and only A to Z ignore case. */
  private fun sqlLike(text: String, pattern: String): Boolean {
    val regex = buildString {
      for (c in sqlLower(pattern)) append(
        when (c) {
          // Any character, line breaks too (DOT_MATCHES_ALL, which common Kotlin lacks).
          '%' -> "[\\s\\S]*"
          '_' -> "[\\s\\S]"
          else -> Regex.escape(c.toString())
        }
      )
    }
    return Regex(regex).matches(sqlLower(text))
  }

  companion object {
    const val CHECKING_KEY_PREFIX = "checking|"
    const val BANK_KEY_PREFIX = "teller|"
    const val STAND_IN_PREFIX = "alert|"
    const val DEPOSIT_STAND_IN = "alert|deposit|"
    const val IMPORT_MATCH_DAYS = 2
    const val ALERT_MATCH_DAYS = 3
    const val PAYMENT_MATCH_DAYS = 3
    const val CUSHION_MATCH_DAYS = 4
    const val WAIT_MATCH_DAYS = 30L

    /** A bank row and a bank sync row this many days apart, for the same amount, are the same money. */
    const val SAME_MONEY_DAYS = 2

    /** The day each statement with a date without a year was first read, by the file's hash. Stays on this phone. */
    const val READ_DAYS_KEY = "statement_read_days"
    private const val READ_DAYS_KEPT = 100

    /**
     * The start of a payment's same_money when a bank row showed it (a checking export or bank sync): bank|date|cents|n,
     * with n counting payments already kept for that day and amount.
     */
    const val SAME_MONEY_PREFIX = "bank|"
    private const val SOURCE_FILE = 0
    private const val SOURCE_ALERT = 1
    private const val SOURCE_BANK = 2
  }
}

/** What the PC says after importing bank files (WaypointWorker.ImportStatementsReply), word for word. */
object ImportReply {
  fun describe(results: List<ImportResult>, problems: List<String>): String {
    if (results.isEmpty()) return "Couldn't import that file. ${problems.distinct().joinToString(" ")}".trimEnd()
    val waitsResolved = results.sumOf { it.waitsResolved }
    val added = results.sumOf { it.added }
    val skipped = results.sumOf { it.skipped }
    val counted = if (skipped == 1) "1 was already counted." else "$skipped were already counted."
    val questions = results.sumOf { it.questions }
    var reply = when {
      added > 0 -> "Added $added ${if (added == 1) "purchase" else "purchases"} to Budget.${if (skipped > 0) " $counted" else ""}"
      skipped > 0 -> "Nothing new. ${if (skipped == 1) "That one was" else "All $skipped were"} already counted."
      questions > 0 -> ""
      else -> "There was nothing to add from that file."
    }
    val app = BankProfiles.current.statements.paymentAppName
    reply += when (questions) {
      0 -> ""
      1 -> " 1 payment from $app is waiting on Budget to say what it was."
      else -> " $questions payments from $app are waiting on Budget to say what they were."
    }
    reply = reply.trimStart()
    if (waitsResolved > 0) reply += " $waitsResolved from your wait list marked bought."
    reply += when (val unreadable = results.sumOf { it.unreadable }) {
      0 -> ""
      1 -> " 1 row couldn't be read, so it was left out."
      else -> " $unreadable rows couldn't be read, so they were left out."
    }
    return if (problems.isEmpty()) reply
    else "$reply ${if (problems.size == 1) "1 file" else "${problems.size} files"} couldn't be imported. ${problems.distinct().joinToString(" ")}"
  }
}
