package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.LocalDate

/*
 * Payment app money, ported from the PC (src/Waypoint.Core/Budget/PaymentAppMoney.cs and PaymentAppImport.cs) with
 * the same words. Money that came in through the payment app is never taken as a repayment on its own: each payment
 * asks what it was, with three equal answers, and the answer can be changed later.
 */

/** Part of a payment that paid back one purchase. [title] is the purchase's name, when it's still there. */
data class RepaymentShare(val itemId: Long, val title: String?, val cents: Long, val itemUid: String = "")

/**
 * Money that came in through the payment app, and what the person said it was. [key] is where it was read from, made
 * the same way on every device. [answer] is one of [PaymentAppAnswers]' kept values, and [rest] what money left after
 * the shares was (income or moved), or null when not said yet. [answerId] is the paid back answer's ID, which its
 * shares carry; only shares with it count, and [shares] holds only those.
 */
data class PaymentAppRepayment(
  val key: String,
  val payer: String,
  val cents: Long,
  val note: String?,
  val receivedOn: LocalDate,
  val answer: String = PaymentAppAnswers.WAITING,
  val shares: List<RepaymentShare> = emptyList(),
  val rest: String? = null,
  val answerId: String? = null,
) {
  val sharedCents: Long get() = shares.sumOf { it.cents }

  /** What isn't a share of a purchase. */
  val leftCents: Long get() = cents - sharedCents

  /** Not answered, or paid back in part with the rest not said yet. */
  val isWaiting: Boolean get() = answer == PaymentAppAnswers.WAITING || (answer == PaymentAppAnswers.PAID_BACK && rest == null && leftCents > 0)
}

/** A purchase a waiting payment might have paid back. [leftCents] is what's still unrepaid on it. */
data class RepaymentCandidate(val itemId: Long, val title: String, val date: LocalDate, val leftCents: Long)

/** A waiting payment as the Budget page asks about it, with the purchases it might have paid back. */
data class RepaymentQuestion(val repayment: PaymentAppRepayment, val candidates: List<RepaymentCandidate>)

/** The answers to "What was it?", as they're kept (repayments.status and rest) and synced, and the words for them. */
object PaymentAppAnswers {
  const val WAITING = "pending"

  /** Paid me back for what I bought. Each share comes off its purchase's spending, never past what it cost. */
  const val PAID_BACK = "repaid"

  /** Money I earned or was given. It counts as income. */
  const val INCOME = "income"

  /** Moved my own money. It isn't counted anywhere. */
  const val MOVED = "moved"

  /**
   * Paid back before answers were kept this way: an older PC added the money straight onto one purchase's repaid
   * amount, and it stays there exactly as it was. It counts nowhere else, and it can't be taken back here, since the
   * purchase's repaid amount already holds it; that's changed on the purchase.
   */
  const val SETTLED = "matched"

  const val PAID_BACK_CHOICE = "Paid me back for what I bought"
  const val INCOME_CHOICE = "Money I earned or was given"
  const val MOVED_CHOICE = "Moved my own money"

  /** The question, the same on the PC, the phone and Discord. */
  fun question(money: PaymentAppRepayment): String {
    val reason = money.note?.takeIf { it.isNotEmpty() }?.let { " for $it" } ?: ""
    return "${m(money.cents)} came in from ${money.payer}$reason on ${BudgetText.short(money.receivedOn)}. What was it?"
  }

  /** What a waiting payment asks: the question, or once some of it paid back purchases, what the rest was. */
  fun ask(money: PaymentAppRepayment): String = if (money.sharedCents > 0) restQuestion(money) else question(money)

  /** Asked once some of it paid back purchases and the rest isn't said yet. */
  fun restQuestion(money: PaymentAppRepayment): String =
    "${m(money.sharedCents)} of ${money.payer}'s ${m(money.cents)} paid back ${titles(money.shares)}. ${m(money.leftCents)} is left. What was the rest?"

  /** An answered one in a line, such as "$20.00 from Alex Rivera, Dec 3: paid back Blue Plate". */
  fun answered(money: PaymentAppRepayment): String {
    val said = when (money.answer) {
      PAID_BACK -> "paid back ${titles(money.shares)}${restWords(money)}"
      INCOME -> "money earned or given"
      SETTLED -> "paid back a purchase (kept on the purchase from before)"
      else -> "my own money moved"
    }
    return "${m(money.cents)} from ${money.payer}, ${BudgetText.short(money.receivedOn)}: $said"
  }

  private fun restWords(money: PaymentAppRepayment): String = if (money.leftCents <= 0) "" else when (money.rest) {
    INCOME -> ", and ${m(money.leftCents)} was money earned or given"
    MOVED -> ", and ${m(money.leftCents)} was my own money moved"
    else -> ""
  }

  /** The reply once shares are kept, and what happened to the rest. */
  fun paidBackReply(money: PaymentAppRepayment): String {
    val reply = "Marked ${m(money.sharedCents)} from ${money.payer} repaid on ${titles(money.shares)}"
    if (money.leftCents <= 0) return reply
    return when (money.rest) {
      INCOME -> "$reply. The other ${m(money.leftCents)} counts as income"
      MOVED -> "$reply. The other ${m(money.leftCents)} won't count in your budget"
      else -> "$reply. ${m(money.leftCents)} is left. What was the rest?"
    }
  }

  fun countsAsIncome(money: PaymentAppRepayment): String = "${m(money.cents)} from ${money.payer} counts as income"

  fun notCounted(money: PaymentAppRepayment): String = "${m(money.cents)} from ${money.payer} won't count in your budget"

  fun askedAgain(money: PaymentAppRepayment): String = "Asking again about ${m(money.cents)} from ${money.payer}"

  /** What Change on an answered one is called for a screen reader. */
  fun changeName(money: PaymentAppRepayment): String = "Change the answer for ${m(money.cents)} from ${money.payer}"

  const val ALREADY_ANSWERED = "That payment is already answered"

  const val ALREADY_WAITING = "That payment is already waiting for an answer"

  /** When an answer from before can't be taken back, since it's part of the purchase's repaid amount. */
  const val SETTLED_BEFORE = "That one was kept on the purchase before answers could be changed. Change what's repaid on the purchase instead."

  /** Whether an answer can be taken back and asked again. */
  fun canChange(money: PaymentAppRepayment): Boolean = money.answer != SETTLED

  const val NONE_WAITING = "No payment is waiting for an answer"

  /** Said above the purchases to pick from, or when there are none. */
  const val PICK_PURCHASE = "Which purchases? Pick one or more."

  const val NO_PURCHASE_FITS = "No recent purchase has anything left to pay back. Use Record repayment on the purchase instead."

  /** When the shares come to more than the payment. */
  fun tooMuch(money: PaymentAppRepayment): String = "The shares come to more than ${m(money.cents)}. Make them add up to that or less."

  /** When the rest isn't said but has to be, such as on the Budget page. */
  const val SAY_THE_REST = "Some of it is left. Say what the rest was: money earned or given, or your own money moved."

  /**
   * A typed reply where some names found purchases and some didn't: what was kept, which weren't found, and when money
   * is left, what it could be for and that the rest can be said instead.
   */
  fun partlyFound(money: PaymentAppRepayment, notFound: String, candidates: String?): String {
    val kept = "Marked ${m(money.sharedCents)} from ${money.payer} repaid on ${titles(money.shares)}. Couldn't find a recent $notFound purchase"
    return if (money.leftCents <= 0) "$kept, and nothing is left of the payment for it."
    else "$kept, so ${m(money.leftCents)} is left. Pick a purchase or say what the rest was. ${candidates ?: ""}".trimEnd()
  }

  /** "A", "A and B", "A, B and C", for names as they were typed. */
  fun names(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names[0]
    else -> "${names.dropLast(1).joinToString(", ")} and ${names.last()}"
  }

  /** "A", "A and B", "A, B and C". */
  fun titles(shares: List<RepaymentShare>): String {
    val names = shares.map { share -> share.title?.let(MerchantName::clean) ?: "a purchase" }
    return when (names.size) {
      0 -> "nothing"
      1 -> names[0]
      else -> "${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    }
  }

  /**
   * The usual split of a payment across picked purchases: each filled up to what's left on it, in the order picked,
   * until the money runs out. A purchase the money doesn't reach gets nothing.
   */
  fun split(cents: Long, picked: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
    val shares = ArrayList<Pair<Long, Long>>()
    var left = cents
    for ((item, room) in picked) {
      val share = minOf(left, maxOf(room, 0))
      if (share > 0) {
        shares += item to share
        left -= share
      }
    }
    return shares
  }

  /** A candidate in a few words: the merchant, the day, and what's still unrepaid on it. */
  fun describe(candidate: RepaymentCandidate): String = "${candidate.title}, ${BudgetText.short(candidate.date)}, ${m(candidate.leftCents)} left"

  /** A candidate as the Budget page lists it to pick, marked once picked. */
  fun candidateLabel(candidate: RepaymentCandidate, picked: Boolean): String =
    "${if (picked) "Picked:  " else ""}${BudgetText.short(candidate.date)}  ·  ${candidate.title}  ·  ${m(candidate.leftCents)} unrepaid"

  private fun m(cents: Long): String = BudgetText.money(cents)
}

/**
 * Reads the payment app's own export, as the payment app profile's columns describe it (the PC's PaymentAppImport).
 * Only money that came in is kept, each with who sent it and their note, to ask what it was. Money sent or moved out
 * isn't. Checked against the PC by shared/budget/import-vectors.json.
 */
object PaymentAppExports {
  /** The app's exports can start with a line or two about the account before the column names. */
  private const val HEADER_SEARCH_RECORDS = 5

  /** The key of money read from the app's own export. */
  const val KEY_PREFIX = "app|"

  private fun profiles(): StatementProfiles = BankProfiles.current.statements

  fun isExport(csv: String): Boolean = findHeader(StatementCsv.records(csv).take(HEADER_SEARCH_RECORDS)) != null

  /**
   * The money that came in, and how many rows couldn't be read (no date or amount). Rows without an ID, such as a
   * balance line, and rows whose status isn't done yet are passed over without counting as unreadable. [dates] is
   * what's known about which comes first in the app's dates, and where what the file showed is put.
   */
  fun read(csv: String, today: LocalDate, dates: DateOrderKnown = DateOrderKnown()): Pair<List<PaymentAppRepayment>, Int> {
    val app = profiles()
    val records = StatementCsv.records(csv)
    val (at, columns) = findHeader(records.take(HEADER_SEARCH_RECORDS)) ?: return emptyList<PaymentAppRepayment>() to 0
    val order = StatementShape.orderOf(
      records.drop(at + 1).map { if (cell(it.cells, columns.id).isNotEmpty()) cell(it.cells, columns.date) else "" },
      ',',
      today,
      records.take(at + 1).flatMap { it.cells }.joinToString("\n"),
      dates,
    )
    val money = ArrayList<PaymentAppRepayment>()
    var unreadable = 0
    for (record in records.drop(at + 1)) {
      val id = cell(record.cells, columns.id)
      if (id.isEmpty()) continue
      val status = cell(record.cells, columns.status)
      if (status.isNotEmpty() && app.paymentAppDoneStatuses.isNotEmpty() && app.paymentAppDoneStatuses.none { it.trim().equals(status, ignoreCase = true) }) continue
      val day = StatementCsv.readDate(cell(record.cells, columns.date), today, order)
      val value = StatementCsv.readAmount(cell(record.cells, columns.amount).replace(" ", ""))
      if (day == null || value == null) {
        unreadable++
        continue
      }
      val cents = StatementCsv.cents(value)
      if (cents <= 0) continue
      val from = cell(record.cells, columns.from)
      val note = cell(record.cells, columns.note)
      money += PaymentAppRepayment(KEY_PREFIX + id, from.ifEmpty { app.paymentAppName }, cents, note.ifEmpty { null }, day)
    }
    return money to unreadable
  }

  private data class Columns(val id: Int, val date: Int, val from: Int, val note: Int, val amount: Int, val status: Int)

  /** The record with the column names, and where each column is. Note and status can be missing. */
  private fun findHeader(records: List<CsvRecord>): Pair<Int, Columns>? {
    val names = profiles().paymentAppColumns
    records.forEachIndexed { at, record ->
      val cells = record.cells.map { it.trim().trim('﻿') }
      fun find(name: String?): Int = if (name.isNullOrBlank()) -1 else cells.indexOfFirst { it.equals(name.trim(), ignoreCase = true) }
      val columns = Columns(find(names.id), find(names.date), find(names.from), find(names.note), find(names.amount), find(names.status))
      if (columns.id >= 0 && columns.date >= 0 && columns.from >= 0 && columns.amount >= 0) return at to columns
    }
    return null
  }

  private fun cell(cells: List<String>, column: Int): String = if (column >= 0 && column < cells.size) cells[column].trim() else ""
}

/** The column names (case ignored) in the payment app's own export (the PC's PaymentAppColumns). */
data class PaymentAppColumns(
  val id: String = "ID",
  val date: String = "Date",
  val from: String = "From",
  val note: String = "Note",
  val amount: String = "Amount",
  val status: String = "Status",
)
