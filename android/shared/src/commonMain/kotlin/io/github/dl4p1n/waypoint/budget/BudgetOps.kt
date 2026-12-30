package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Cents
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * What a change said, as the PC's OpReply: [isAnswer] keeps a form open to show it (a question back, or an answer
 * such as "Can I afford this?"), and [itemId] is the purchase it added, so the page can offer to take it back. [undo]
 * is the change that takes this one back, when the page should offer Undo for it, such as after a repayment.
 */
data class OpReply(val text: String, val isAnswer: Boolean = false, val itemId: Long? = null, val undo: (BudgetOps.() -> OpResult?)? = null)

/**
 * One write a change makes, in the PC's terms. BudgetStore turns each into a plain Room write, so the sync
 * triggers log it. Names are matched the way the PC's SQL matches them.
 */
sealed interface BudgetWrite {
  /** A purchase typed on the Budget page. [category] is "" for Uncategorized. */
  data class AddExpense(val title: String, val dueDate: LocalDate, val amountCents: Long, val category: String, val createdAt: String) : BudgetWrite

  data class SetExpenseCategory(val id: Long, val category: String?) : BudgetWrite

  /** Every purchase the merchant rule [match] (lower case) covers moves to [category] ([MerchantName.ruleCovers]). */
  data class CategorizeMatching(val match: String, val category: String) : BudgetWrite {
    fun covers(title: String): Boolean = MerchantName.ruleCovers(BudgetText.fold(title), match)
  }

  data class SetOneOff(val id: Long, val oneOff: Boolean) : BudgetWrite

  data class SetReimbursed(val id: Long, val cents: Long) : BudgetWrite

  /** Deleting a purchase cancels it, as the PC deletes any item, so Undo brings it back. */
  data class SetCanceled(val id: Long, val canceled: Boolean) : BudgetWrite

  /** A category by its exact name: added at the end, or its cap and period changed. */
  data class SaveCategory(val name: String, val monthlyCents: Long?, val period: BudgetPeriod) : BudgetWrite

  /** The PC's MoveCategory: purchases and rules follow, and an existing [to] merges with its own cap winning. */
  data class MoveCategory(val from: String, val to: String) : BudgetWrite

  /** An account by its exact name: added at the end, or everything but its place changed. */
  data class SaveAccount(val account: AccountRow) : BudgetWrite

  /** An account taken off the budget by its exact name. Its purchases, payments and bills stay. */
  data class DeleteAccount(val name: String) : BudgetWrite

  /** A removed account put back where it stood, unless one with its name is there by then. */
  data class RestoreAccount(val account: AccountRow) : BudgetWrite

  data class SaveMerchantRule(val match: String, val category: String) : BudgetWrite

  /** A merchant rule forgotten, by its exact match: Undo for one that was new. */
  data class DeleteMerchantRule(val match: String) : BudgetWrite

  data class AddWait(val description: String, val priceCents: Long, val addedAt: String, val hours: Int, val reason: String?) : BudgetWrite

  data class SetWaitDecision(val id: Long, val decision: String) : BudgetWrite

  data class AddIncome(val receivedOn: LocalDate, val source: String, val amountCents: Long) : BudgetWrite

  /** A synced setting, kept as the row with uid pref:<key>. */
  data class SetPreference(val key: String, val value: String) : BudgetWrite
  data class SetCheckingCents(val importKey: String, val cents: Long) : BudgetWrite

  /** A new schedule row; its id is ignored. */
  data class AddSchedule(val row: ScheduleRow) : BudgetWrite

  /** The main paycheck changed in place: amount, days, pattern and anchor, as the PC's SavePaycheck. */
  data class UpdatePaycheck(val id: Long, val amountCents: Long, val days: String, val pattern: PayPattern, val anchor: LocalDate?) : BudgetWrite

  /** A bill changed in place, its card too, as the PC's UpdateBill. */
  data class UpdateBill(val id: Long, val amountCents: Long, val days: String, val pattern: PayPattern, val anchor: LocalDate?, val account: String?) : BudgetWrite

  /** A bill taken off the schedule. Only rows with a negative amount go. */
  data class DeleteBill(val id: Long) : BudgetWrite

  /** A pay calendar's dates for one schedule row, which a new schedule replaces. */
  data class ClearPayCalendar(val scheduleId: Long) : BudgetWrite

  /** Kept only when no row has its import key yet (INSERT OR IGNORE). */
  data class AddCheckingActivity(val row: CheckingActivityRow) : BudgetWrite

  /** A checking row taken away, such as a stand-in the real row from an export replaces. */
  data class DeleteCheckingActivity(val importKey: String) : BudgetWrite

  /** A purchase read from a bank file, with its own uid so a match can point at it. Its id is ignored. */
  data class ImportExpense(val row: ExpenseRow) : BudgetWrite

  /** An imported row matched to a purchase already counted, which keeps it out of the budget. */
  data class AddImportMatch(val row: ImportMatchRow) : BudgetWrite

  /** A payment to a card read from a bank file. Kept only when no row has its import key yet. */
  data class AddCardPayment(val row: CardPaymentRow) : BudgetWrite

  /** A paycheck that came in, replacing any for the same label and due day. */
  data class RecordDeposit(val row: PayDepositRow) : BudgetWrite

  data class AddCreditScore(val onDate: LocalDate, val score: Int, val source: String?, val note: String?, val addedAt: String) : BudgetWrite

  /** Payment app money to ask about. Kept only when no row has its key yet (INSERT OR IGNORE). */
  data class AddRepayment(val row: RepaymentRow) : BudgetWrite

  /** A payment took [alsoKey], the same money read the other way, as its other read. */
  data class SetRepaymentAlsoKey(val repaymentKey: String, val alsoKey: String) : BudgetWrite

  /**
   * A share of a payment for one purchase, carrying its answer's ID: added to the share that answer already has for
   * that purchase, or a new one.
   */
  data class AddRepaymentShare(val repaymentKey: String, val itemUid: String, val cents: Long, val answerId: String) : BudgetWrite

  /** What a payment was: its status, what the rest was, and the paid back answer's ID (null for the other answers). */
  data class SetRepaymentAnswer(val repaymentKey: String, val status: String, val rest: String?, val answerId: String?) : BudgetWrite

  /** Every share of a payment, taken back with its answer: the ones made here (by key) and its answer's (by [answerId]). */
  data class DeleteRepaymentShares(val repaymentKey: String, val answerId: String?) : BudgetWrite
}

/** A change's reply and the writes that make it. A question back has no writes. */
data class OpResult(val reply: OpReply, val writes: List<BudgetWrite> = emptyList()) {
  constructor(text: String, isAnswer: Boolean = false) : this(OpReply(text, isAnswer))
}

/**
 * The Budget page's changes, ported from the PC (WaypointDatabase.Budget.cs, .Pay.cs, .Bills.cs, .Savings.cs,
 * .CreditScores.cs and the forms in BudgetView.xaml.cs), with the same checks and the same words. Each reads [data]
 * as it is and says what to write, so nothing here touches a database. [now] is local wall time and [today] the day
 * the page is on; [zone] gives a balance or score its offset, the way the PC writes a DateTimeOffset. [newAnswerId]
 * makes a new paid back answer's ID.
 */
class BudgetOps(
  private val data: BudgetData,
  private val today: LocalDate,
  private val now: LocalDateTime,
  private val zone: TimeZone = TimeZone.currentSystemDefault(),
  private val newAnswerId: () -> String = ::randomUid,
) {
  private val book = BudgetBook(data, zone, null)

  // ---- Purchases ----

  /**
   * A purchase typed into the Budget page's form. A category picked wins; with none, the merchant's rule places it,
   * and one no rule places is left under Uncategorized so the page asks for a category.
   */
  fun addExpense(title: String, cents: Long?, category: String?, date: LocalDate): OpResult {
    val clean = title.trim()
    if (clean.isEmpty()) return OpResult("What was it for?", true)
    if (cents == null || cents <= 0) return OpResult("How much was it?", true)
    val chosen = if (category.isNullOrBlank()) null else data.categories.firstOrNull { same(it.name, category) }?.name
    val placed = chosen ?: matchCategory(clean) ?: BudgetMath.UNCATEGORIZED
    return OpResult(OpReply("Added ${money(cents)} for $clean"), listOf(BudgetWrite.AddExpense(clean, date, cents, placed, wallTime(now))))
  }

  /** Takes one purchase off the budget. Null when there's no such purchase, or it's already gone. */
  fun deletePurchase(id: Long): OpResult? {
    val purchase = data.expenses.firstOrNull { it.id == id && !it.canceled } ?: return null
    return OpResult(OpReply("Deleted ${money(purchase.amountCents ?: 0)} for ${MerchantName.clean(purchase.title)}"), listOf(BudgetWrite.SetCanceled(purchase.id, true)))
  }

  /** Undo for a delete: the purchase counts again. */
  fun undoDeletePurchase(id: Long): OpResult = OpResult(OpReply(""), listOf(BudgetWrite.SetCanceled(id, false)))

  /** Undo for a purchase just added: "Took it back off the budget", or that it's already gone. */
  fun takeBack(id: Long): OpResult = deletePurchase(id)?.copy(reply = OpReply("Took it back off the budget")) ?: OpResult("That purchase is already gone")

  /**
   * Moves one purchase to a category, from its menu's Change category. Only that purchase moves and nothing is taught,
   * so the merchant's other purchases, in this month and every other, stay where they are.
   */
  fun categorizePurchase(id: Long, category: String): OpResult {
    val target = data.categories.firstOrNull { same(it.name, category) } ?: return OpResult("There's no ${category.trim()} category")
    val title = data.expenses.firstOrNull { it.id == id }?.title ?: return OpResult("Couldn't find that purchase")
    return OpResult(OpReply("Moved this ${MerchantName.clean(title)} purchase to ${target.name}"), listOf(BudgetWrite.SetExpenseCategory(id, target.name)))
  }

  /**
   * Moves every purchase from one purchase's merchant to a category and teaches the merchant, the same as typing
   * "Target was groceries" on the PC (CategorizeMerchant). It's the menu's Change category for every one of a
   * merchant, and says how many moved. One that's deleted, or another copy of one already counted, moves too but
   * isn't counted, since Budget doesn't show it. The rule uses the merchant's clean name when the raw name holds it,
   * so later charges with new store numbers still match. Undo puts them all back.
   */
  fun categorizeMerchant(id: Long, category: String): OpResult {
    val target = data.categories.firstOrNull { same(it.name, category) } ?: return OpResult("There's no ${category.trim()} category")
    val title = data.expenses.firstOrNull { it.id == id }?.title ?: return OpResult("Couldn't find that purchase")
    val clean = MerchantName.clean(title)
    val match = if (title.contains(clean, ignoreCase = true)) clean else title
    val moving = BudgetWrite.CategorizeMatching(BudgetText.fold(match.trim()), target.name)
    val covered = data.expenses.filter { it.id == id || moving.covers(it.title) }
    val moved = covered.count { !it.canceled && book.counted(it) }
    val rule = BudgetText.fold(match)
    val oldRule = data.merchantRules.firstOrNull { it.match == rule }?.category
    val before = covered.filter { it.category != target.name }.associate { it.id to it.category }
    return OpResult(
      OpReply("$clean now counts as ${target.name} ($moved moved)", undo = { undoCategorizeMerchant(clean, target.name, rule, oldRule, before) }),
      listOf(BudgetWrite.SaveMerchantRule(rule, target.name), moving, BudgetWrite.SetExpenseCategory(id, target.name)),
    )
  }

  /**
   * Undo for [categorizeMerchant], as the PC's UndoCategorizeMerchant: each purchase in [before] goes back to its own
   * category and the merchant to [oldRule], or to no rule. One moved somewhere else since then stays where it was put.
   */
  private fun undoCategorizeMerchant(clean: String, category: String, rule: String, oldRule: String?, before: Map<Long, String?>): OpResult {
    val back = data.expenses.filter { it.id in before && it.category == category }.map { BudgetWrite.SetExpenseCategory(it.id, before[it.id]) }
    val taught = data.merchantRules.any { it.match == rule && it.category == category }
    val ruleBack = if (!taught) null else if (oldRule == null) BudgetWrite.DeleteMerchantRule(rule) else BudgetWrite.SaveMerchantRule(rule, oldRule)
    return OpResult(OpReply("$clean is back as it was"), back + listOfNotNull(ruleBack))
  }

  /** A one-off doesn't count against the caps. Turning it off counts it again. */
  fun markPurchaseOneOff(id: Long, oneOff: Boolean = true): OpResult {
    val purchase = data.expenses.firstOrNull { it.id == id && !it.canceled } ?: return OpResult("Couldn't find that purchase")
    val name = MerchantName.clean(purchase.title)
    return OpResult(OpReply(if (oneOff) "$name won't count against your budgets" else "$name counts against your budgets again"), listOf(BudgetWrite.SetOneOff(id, oneOff)))
  }

  /** Money paid back on one purchase, never past what it cost. Undo puts what was recorded back as it was. */
  fun recordRepayment(id: Long, cents: Long?): OpResult {
    if (cents == null || cents <= 0) return OpResult("How much was paid back?", true)
    val purchase = data.expenses.firstOrNull { it.id == id && !it.canceled } ?: return OpResult("Couldn't find that purchase")
    val before = purchase.reimbursedCents
    val repaid = (before + cents).let { total -> purchase.amountCents?.let { minOf(it, total) } ?: total }
    return OpResult(
      OpReply("Marked ${money(cents)} repaid on ${MerchantName.clean(purchase.title)}", undo = { setRecordedRepayment(id, before) }),
      listOf(BudgetWrite.SetReimbursed(id, repaid)),
    )
  }

  /**
   * Sets what's recorded as repaid on one purchase, never past what it cost (SetRecordedRepayment). It's how a
   * repayment is undone: with what was recorded before it, or 0 for none.
   */
  fun setRecordedRepayment(id: Long, cents: Long): OpResult {
    val purchase = data.expenses.firstOrNull { it.id == id && !it.canceled } ?: return OpResult("Couldn't find that purchase")
    val kept = maxOf(0L, minOf(purchase.amountCents ?: 0L, cents))
    val name = MerchantName.clean(purchase.title)
    return OpResult(OpReply(if (kept > 0) "${money(kept)} is marked repaid on $name" else "Nothing is marked repaid on $name now"), listOf(BudgetWrite.SetReimbursed(id, kept)))
  }

  /**
   * Takes back what was recorded as repaid on one purchase, from its menu, so it counts in full again
   * (TakeBackRepayment). Money from the payment app that was answered as paying it back stays, since changing that
   * answer is what takes it back. Undo puts the repayment back.
   */
  fun takeBackRepayment(id: Long): OpResult {
    val purchase = data.expenses.firstOrNull { it.id == id && !it.canceled } ?: return OpResult("Couldn't find that purchase")
    val recorded = purchase.reimbursedCents
    if (recorded <= 0) return OpResult(NOTHING_RECORDED)
    return OpResult(
      OpReply("Took back ${money(recorded)} repaid on ${MerchantName.clean(purchase.title)}", undo = { setRecordedRepayment(id, recorded) }),
      listOf(BudgetWrite.SetReimbursed(id, 0)),
    )
  }

  // ---- Payment app money ----

  /**
   * Paid me back for what I bought, with a share for each purchase (by its id), as the Budget page confirms them
   * (SharePayment). Shares can't come to more than the payment, nor one to more than what's left on its purchase. When
   * money is left over, [rest] says what it was (income or moved); the Budget page has to say, and a pick on a card can
   * leave it to be asked next.
   */
  fun sharePayment(key: String, shares: List<Pair<Long, Long>>, rest: String?, requireRest: Boolean = true): OpResult = share(key, shares, rest, requireRest).first

  /** [sharePayment], with the payment as it is after, or null when nothing was kept. */
  private fun share(key: String, shares: List<Pair<Long, Long>>, rest: String?, requireRest: Boolean): Pair<OpResult, PaymentAppRepayment?> {
    fun no(result: OpResult) = result to null
    require(rest == null || rest == PaymentAppAnswers.INCOME || rest == PaymentAppAnswers.MOVED) { "The rest can only be ${PaymentAppAnswers.INCOME} or ${PaymentAppAnswers.MOVED}." }
    val repayment = book.repayment(key)?.takeIf { it.isWaiting } ?: return no(OpResult(PaymentAppAnswers.ALREADY_ANSWERED))
    val asked = LinkedHashMap<Long, Long>()
    for ((item, cents) in shares) if (cents > 0) asked[item] = (asked[item] ?: 0) + cents
    if (asked.isEmpty()) return no(OpResult("Pick at least one purchase, with a share above \$0.00.", true))
    if (asked.values.sum() > repayment.leftCents) return no(OpResult(PaymentAppAnswers.tooMuch(repayment), true))

    val open = book.openPurchases(EARLIEST_DAY, LATEST_DAY).associateBy { it.row.id }
    for ((item, cents) in asked) {
      val row = open[item] ?: return no(OpResult("Couldn't find that purchase"))
      if (cents > row.leftCents) return no(OpResult("That's more than is left to pay back on ${MerchantName.clean(row.row.title)} (${money(row.leftCents)}).", true))
    }
    val leftAfter = repayment.leftCents - asked.values.sum()
    if (leftAfter > 0 && rest == null && requireRest) return no(OpResult(PaymentAppAnswers.SAY_THE_REST, true))

    // More shares for one partly paid back keep its answer; otherwise this is a new answer with its own ID.
    val answerId = repayment.answerId?.takeIf { repayment.sharedCents > 0 } ?: newAnswerId()
    val writes = ArrayList<BudgetWrite>()
    val after = ArrayList(repayment.shares)
    for ((item, cents) in asked) {
      val row = open.getValue(item).row
      writes += BudgetWrite.AddRepaymentShare(key, row.uid, cents, answerId)
      val index = after.indexOfFirst { it.itemUid == row.uid }
      if (index >= 0) after[index] = after[index].copy(cents = after[index].cents + cents) else after += RepaymentShare(row.id, row.title, cents, row.uid)
    }
    val keptRest = if (leftAfter > 0 && rest != null) rest else null
    writes += BudgetWrite.SetRepaymentAnswer(key, PaymentAppAnswers.PAID_BACK, keptRest, answerId)
    val kept = repayment.copy(answer = PaymentAppAnswers.PAID_BACK, shares = after, rest = keptRest, answerId = answerId)
    return OpResult(OpReply(PaymentAppAnswers.paidBackReply(kept)), writes) to kept
  }

  /** Money I earned or was given, for one exact payment, or for the rest of one partly paid back. */
  fun countRepaymentAsIncome(key: String): OpResult = answerRepayment(key, PaymentAppAnswers.INCOME)

  /** Moved my own money, for one exact payment, or for the rest of one partly paid back. */
  fun clearRepayment(key: String): OpResult = answerRepayment(key, PaymentAppAnswers.MOVED)

  /** Only a payment still waiting is answered, so one answered meanwhile keeps its answer. */
  private fun answerRepayment(key: String, answer: String): OpResult {
    val repayment = book.repayment(key)?.takeIf { it.isWaiting } ?: return OpResult(PaymentAppAnswers.ALREADY_ANSWERED)
    // Partly paid back, it's the rest that's answered and the answer's ID stays; otherwise the whole payment.
    val after = if (repayment.answer == PaymentAppAnswers.PAID_BACK && repayment.sharedCents > 0) repayment.copy(rest = answer)
    else repayment.copy(answer = answer, rest = null, answerId = null, shares = emptyList())
    val reply = when {
      after.answer == PaymentAppAnswers.PAID_BACK -> PaymentAppAnswers.paidBackReply(after)
      answer == PaymentAppAnswers.INCOME -> PaymentAppAnswers.countsAsIncome(after)
      else -> PaymentAppAnswers.notCounted(after)
    }
    return OpResult(OpReply(reply), listOf(BudgetWrite.SetRepaymentAnswer(key, after.answer, after.rest, after.answerId)))
  }

  /** Takes an answer back, so the payment is asked about again. Every share comes off its purchase with it. */
  fun reopenRepayment(key: String): OpResult {
    val repayment = book.repayment(key)
    if (repayment == null || (repayment.answer == PaymentAppAnswers.WAITING && repayment.sharedCents == 0L)) return OpResult(PaymentAppAnswers.ALREADY_WAITING)
    if (!PaymentAppAnswers.canChange(repayment)) return OpResult(PaymentAppAnswers.SETTLED_BEFORE)
    return OpResult(
      OpReply(PaymentAppAnswers.askedAgain(repayment)),
      listOf(BudgetWrite.DeleteRepaymentShares(key, repayment.answerId), BudgetWrite.SetRepaymentAnswer(key, PaymentAppAnswers.WAITING, null, null)),
    )
  }

  /** One purchase picked: it gets what's left of the payment, up to what's left on it (MatchRepaymentTo). */
  fun matchRepaymentTo(key: String, itemId: Long): OpResult {
    val repayment = book.waitingRepayments().firstOrNull { it.key == key } ?: return OpResult(PaymentAppAnswers.ALREADY_ANSWERED)
    val match = book.openPurchases(EARLIEST_DAY, LATEST_DAY).firstOrNull { it.row.id == itemId } ?: return OpResult("Couldn't find that purchase")
    return sharePayment(key, PaymentAppAnswers.split(repayment.leftCents, listOf(match.row.id to match.leftCents)), null, requireRest = false)
  }

  /**
   * Purchases named in what was typed, each split from the next by "and", a comma, or the like (the PC's MatchNamed).
   * Each name finds its own purchase, and the money is shared out over them in the order named. When some names find
   * nothing, the ones found are kept and the rest is asked about, rather than turning the whole reply down for one name.
   */
  fun matchRepaymentNamed(key: String, purchase: String?): OpResult {
    val repayment = book.waitingRepayments().firstOrNull { it.key == key } ?: return OpResult(PaymentAppAnswers.ALREADY_ANSWERED)
    if (purchase.isNullOrBlank()) return OpResult("Which purchases was ${repayment.payer}'s ${money(repayment.cents)} for?", true)
    val names = purchase.split(*NAME_SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
    val recent = book.openPurchases(today.minusDays(TYPED_MATCH_LOOK_BACK_DAYS), today)
    val picked = ArrayList<BudgetBook.OpenPurchase>()
    val missing = ArrayList<String>()
    for (name in names.ifEmpty { listOf(purchase) }) {
      // A purchase whose name holds what was typed beats one whose name is only inside it. Then one the money fits
      // inside comes first, then the newest, which is the order they're read in. One already picked is skipped.
      val named = squash(name)
      val match = recent.filter { row -> picked.none { it.row.id == row.row.id } }
        .map { it to nameFit(it.row.title, named) }
        .filter { it.second > 0 }
        .sortedWith(compareByDescending<Pair<BudgetBook.OpenPurchase, Int>> { it.second }.thenByDescending { it.first.leftCents >= repayment.leftCents })
        .firstOrNull()?.first
      if (match == null) missing += name.trim() else picked += match
    }
    val notFound = PaymentAppAnswers.names(missing)
    if (picked.isEmpty()) return OpResult("Couldn't find a recent $notFound purchase. ${describeCandidates(repayment)}")

    val (reply, after) = share(key, PaymentAppAnswers.split(repayment.leftCents, picked.map { it.row.id to it.leftCents }), null, requireRest = false)
    // Shares turned down leave it as it was, and that reply says why.
    if (missing.isEmpty() || after == null || after.sharedCents == repayment.sharedCents) return reply
    // The purchases it now pays back aren't offered, so the candidates read the same as after the write.
    return reply.copy(reply = OpReply(PaymentAppAnswers.partlyFound(after, notFound, if (after.leftCents > 0) describeCandidates(after) else null)))
  }

  /** The purchases it could be for, so a name that didn't match can be typed again or picked. */
  private fun describeCandidates(repayment: PaymentAppRepayment): String {
    val candidates = book.repaymentCandidates(repayment, MAX_CARD_CANDIDATES)
    return if (candidates.isEmpty()) "There are no unrepaid purchases from the few weeks before it."
    else "Recent ones: ${candidates.joinToString("; ") { PaymentAppAnswers.describe(it) }}."
  }

  /** 2 when the purchase's name holds what was typed, 1 when the typed words hold its whole name, 0 when neither. */
  private fun nameFit(title: String, named: String): Int {
    if (named.isEmpty()) return 0
    val shown = listOf(squash(title), squash(MerchantName.clean(title))).filter { it.isNotEmpty() }
    if (shown.any { it.contains(named) }) return 2
    return if (shown.any { it.length >= MIN_WHOLE_NAME && named.contains(it) }) 1 else 0
  }

  /** Letters only, in lower case. */
  private fun squash(text: String): String = text.filter { it.isLetter() }.lowercase()

  // ---- Categories ----

  /** A new category. A cap is optional, and a weekly one keeps its monthly amount. */
  fun addCategory(name: String, monthlyCents: Long?, period: BudgetPeriod): OpResult {
    val clean = name.trim()
    if (clean.isEmpty()) return OpResult("It needs a name.", true)
    if (data.categories.any { same(it.name, clean) }) return OpResult("There's already a $clean category.", true)
    val cap = monthlyCents?.let { " with ${money(it)} a month" } ?: ""
    return OpResult(OpReply("Added $clean$cap"), listOf(BudgetWrite.SaveCategory(clean, monthlyCents, period)))
  }

  /** Set a budget. A new name becomes a monthly category. [cents] null is the form's "How much a month?". */
  fun setCap(name: String?, cents: Long?): OpResult {
    if (cents == null || name == null) return OpResult("How much a month?", true)
    val existing = data.categories.firstOrNull { same(it.name, name) }
    val named = existing?.name ?: name
    return OpResult(
      OpReply("$named budget is now ${money(cents)} a month"),
      listOf(BudgetWrite.SaveCategory(named, cents, existing?.let { BudgetPeriod.valueOf(it.period) } ?: BudgetPeriod.Month)),
    )
  }

  /** Watch by the week or by the month: [period] is "week" or "month". */
  fun setPeriod(name: String, period: String?): OpResult {
    val category = data.categories.firstOrNull { same(it.name, name) } ?: return OpResult("Couldn't update $name")
    val chosen = when (period?.trim()?.lowercase()) {
      "week", "weekly" -> BudgetPeriod.Week
      "month", "monthly" -> BudgetPeriod.Month
      else -> return OpResult("Couldn't update ${category.name}")
    }
    return OpResult(
      OpReply("${category.name} is now ${if (chosen == BudgetPeriod.Week) "weekly" else "monthly"}"),
      listOf(BudgetWrite.SaveCategory(category.name, category.monthlyCents, chosen)),
    )
  }

  /** A new name, which its purchases and merchant rules move to. A name already there merges the two. */
  fun renameCategory(from: String, to: String): OpResult {
    val category = data.categories.firstOrNull { same(it.name, from) } ?: return OpResult("Couldn't update $from")
    val target = data.categories.firstOrNull { it.name.lowercase() == to.trim().lowercase() }?.name ?: to.trim()
    return OpResult(OpReply("${category.name} is now ${to.trim()}"), listOf(BudgetWrite.MoveCategory(category.name, target)))
  }

  // ---- Balances ----

  /** Sets an account's balance as of today. The account is the one [name] means ([BudgetAccount.named]). */
  fun setBalance(name: String, cents: Long): OpResult {
    val account = findAccount(name) ?: return noAccount(name)
    return OpResult(OpReply("${account.name} is now ${money(cents)}"), listOf(BudgetWrite.SaveAccount(account.copy(balanceCents = cents, updatedOn = today.toString(), setAt = setMoment()))))
  }

  /**
   * A new account and its balance. The same name again sets that account's balance instead. A new savings, cushion or
   * invested account added while a savings goal is running raises the goal's start by what it holds (StartGoalAfter),
   * since that money wasn't saved toward the goal.
   */
  fun addAccount(name: String, kind: AccountKind, cents: Long): OpResult {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return OpResult("What's the account called?")
    data.accounts.sortedWith(accountOrder).firstOrNull { same(it.name, trimmed) }?.let { existing ->
      return OpResult(OpReply("${existing.name} is now ${money(cents)}"), listOf(BudgetWrite.SaveAccount(existing.copy(balanceCents = cents, updatedOn = today.toString(), setAt = setMoment()))))
    }
    val goalStart = book.savingsGoal()
      ?.takeIf { kind == AccountKind.Savings || kind == AccountKind.Cushion || kind == AccountKind.Invested }
      ?.let { BudgetWrite.SetPreference(BudgetBook.GOAL_START_KEY, (it.startCents + cents).toString()) }
    return OpResult(OpReply("Added $trimmed at ${money(cents)}"), listOfNotNull(BudgetWrite.SaveAccount(AccountRow(trimmed, kind.name, cents, today.toString(), setAt = setMoment())), goalStart))
  }

  /**
   * Takes an account off the budget, from Set a balance's Remove an account (RemoveAccount): one typed by mistake, a
   * closed card, or one bank sync made under another name. Only the balance goes. Its purchases, payments and bills
   * stay, and a bill charged to a card that's gone counts against checking. A savings, cushion or invested account
   * leaves a running savings goal's progress where it was. One the PC's bank sync still counts isn't removed, since
   * its next sync would add it again: [LinkedAccounts] are the names it sent. A PC on an older version sends none, and
   * there such an account goes and comes back. Undo puts it back.
   */
  fun removeAccount(name: String?): OpResult {
    if (name.isNullOrBlank()) return OpResult("Which account?", true)
    val account = findAccount(name) ?: run {
      val several = accountsNamed(name)
      return OpResult(if (several.size > 1) "Which account: ${several.joinToString(", ") { it.name }}?" else "There's no account called ${name.trim()}.", true)
    }
    if (LinkedAccounts.parse(data.preferences[LinkedAccounts.PREFERENCE_KEY]).any { same(it, account.name) }) {
      return OpResult(LinkedAccounts.cantRemove(account.name), true)
    }
    // What it holds today, the way the goal counts it, so taking it away leaves what's been saved as it was.
    val held = book.currentAccounts(today).firstOrNull { it.name == account.name }?.balanceCents ?: account.balanceCents
    val goal = book.savingsGoal()?.takeIf { held != 0L && account.kind in SAVINGS_KINDS }
    val bills = book.bills().filter { bill -> bill.account?.let { same(it, account.name) } == true }.map { it.label }
    val counted = if (bills.isEmpty()) "" else " ${listed(bills)} now ${if (bills.size == 1) "counts" else "count"} against checking."
    return OpResult(
      OpReply("Removed ${account.name}. Its purchases stay.$counted", undo = { restoreAccount(account, if (goal == null) 0 else held) }),
      listOfNotNull(BudgetWrite.DeleteAccount(account.name), goal?.let { BudgetWrite.SetPreference(BudgetBook.GOAL_START_KEY, (it.startCents - held).toString()) }),
    )
  }

  /** Undo for [removeAccount]: the account is back where it stood, and the goal's start is back up by [goalCents]. */
  fun restoreAccount(account: AccountRow, goalCents: Long): OpResult {
    if (data.accounts.any { same(it.name, account.name) }) return OpResult("There's already an account called ${account.name}.")
    val goal = book.savingsGoal()?.takeIf { goalCents != 0L }
    return OpResult(
      OpReply("Put ${account.name} back"),
      listOfNotNull(BudgetWrite.RestoreAccount(account), goal?.let { BudgetWrite.SetPreference(BudgetBook.GOAL_START_KEY, (it.startCents + goalCents).toString()) }),
    )
  }

  /** The Set a balance form: an account picked, or [newAccount] with its name and kind. */
  fun setBalanceForm(account: String?, newAccount: Boolean, name: String, kind: AccountKind?, cents: Long?): OpResult = when {
    cents == null -> OpResult("What's the balance now?", true)
    account == null && !newAccount -> OpResult("Which account?", true)
    !newAccount -> setBalance(account!!, cents)
    name.isEmpty() -> OpResult("What's the account called?", true)
    else -> addAccount(name, kind ?: AccountKind.Checking, cents)
  }

  /**
   * The Budget page's Set a card limit, for one card (SetCardLimit): its limit, and the days of the month its
   * statement closes and its autopay comes out of checking. A field left empty keeps what the card has, and 0 or
   * "none" clears a day.
   */
  fun setCardLimit(card: String?, cents: Long?, closeDay: String? = null, autopayDay: String? = null): OpResult {
    if (card.isNullOrBlank()) return OpResult("Which card?", true)
    val close = CardDay.read(closeDay) ?: return OpResult("What day of the month does it close, such as 21?", true)
    val autopay = CardDay.read(autopayDay) ?: return OpResult("What day of the month is autopay, such as 15?", true)
    if ((cents != null && cents <= 0) || (cents == null && close == CardDay.KEEP && autopay == CardDay.KEEP)) return OpResult("What's the card's limit?", true)
    val account = findAccount(card) ?: return noAccount(card)
    val changed = account.copy(
      limitCents = cents ?: account.limitCents,
      closeDay = if (close == CardDay.KEEP) account.closeDay else close.day,
      autopayDay = if (autopay == CardDay.KEEP) account.autopayDay else autopay.day,
    )
    return OpResult(OpReply(CardDay.describe(account.name, cents, close, autopay)), listOf(BudgetWrite.SaveAccount(changed)))
  }

  // ---- Income and the wait list ----

  /** The New income form: money outside the paycheck, with a quarter set aside for taxes. */
  fun addIncome(source: String, cents: Long?): OpResult {
    if (source.isEmpty()) return OpResult("Where did it come from?", true)
    if (cents == null || cents <= 0) return OpResult("How much was it?", true)
    val taxes = Decimal.of(cents).multiply(FREELANCE_TAX_SHARE).setScale(0, RoundingMode.DOWN).toLong()
    return OpResult(OpReply("Logged ${money(cents)} from $source. Set aside about ${money(taxes)} for taxes"), listOf(BudgetWrite.AddIncome(today, source, cents)))
  }

  /** The New waiting purchase form. [hoursText] must be a whole number of hours. */
  fun addWait(name: String, cents: Long?, hoursText: String, reason: String): OpResult {
    if (name.isEmpty()) return OpResult("What is it?", true)
    if (cents == null || cents <= 0) return OpResult("About how much is it?", true)
    val hours = hoursText.takeIf { digitsOnly.matches(it) }?.toIntOrNull()?.takeIf { it > 0 } ?: return OpResult("How many hours should it wait?", true)
    if (hours > BudgetMath.MAX_WAIT_HOURS) return OpResult(BudgetMath.WAIT_TOO_LONG, true)
    return OpResult(OpReply("$name is on the wait list for $hours hours"), listOf(BudgetWrite.AddWait(name, cents, wallTime(now), hours, reason.ifEmpty { null })))
  }

  /** Bought it ("bought") or Let it go ("skipped"). */
  fun resolveWaitItem(id: Long, decision: String): OpResult {
    val wait = data.waitList.firstOrNull { it.id == id && it.decision == null } ?: return OpResult("That's already off the wait list")
    return OpResult(OpReply("${wait.description} is off the wait list"), listOf(BudgetWrite.SetWaitDecision(id, decision)))
  }

  /** [resolveWaitItem] by the wait's uid, as a notification names it: a row's id isn't the same after a restore. */
  fun resolveWait(uid: String, decision: String): OpResult = resolveWaitItem(data.waitList.firstOrNull { it.uid == uid }?.id ?: -1, decision)

  fun setDefaultWaitHours(text: String?): OpResult {
    val hours = text?.trim()?.takeIf { signedDigits.matches(it) }?.toIntOrNull()?.takeIf { it > 0 } ?: return OpResult("How many hours should the wait list wait?", true)
    if (hours > BudgetMath.MAX_WAIT_HOURS) return OpResult(BudgetMath.WAIT_TOO_LONG, true)
    return OpResult(OpReply("New wait list items will wait $hours hours"), listOf(BudgetWrite.SetPreference(BudgetBook.WAIT_HOURS_KEY, hours.toString())))
  }

  // ---- Pay ----

  /** [pattern] is the form's choice: weekly, biweekly, twice_monthly or monthly. */
  fun setPaySchedule(pattern: String?, days: List<String>, cents: Long?, next: LocalDate?): OpResult {
    val current = mainPaycheck()
    var anchor = next
    var dayNumbers = days.mapNotNull { it.toIntOrNull() }.filter { it in 1..31 }
    val kind: PayPattern
    when (pattern?.trim()?.lowercase()) {
      "weekly", "biweekly" -> {
        kind = if (pattern.trim().equals("weekly", ignoreCase = true)) PayPattern.Weekly else PayPattern.Biweekly
        if (anchor == null) return OpResult("What date is your next payday?", true)
        // Saved back as the form showed it, the date is this schedule's own payday, so the weekday stays.
        if (current?.anchor != null && current.pattern == kind && isOwnPayday(current, anchor)) anchor = current.anchor
        dayNumbers = emptyList()
      }
      "twice_monthly" -> {
        kind = PayPattern.MonthDays
        if (dayNumbers.size != 2) return OpResult("Which two days of the month do you get paid?", true)
        anchor = null
      }
      "monthly" -> {
        kind = PayPattern.MonthDays
        // The 29th the form shows in February for a payday on the 31st is still the 31st.
        val first = anchor
        dayNumbers = when {
          dayNumbers.size == 1 -> dayNumbers
          first == null -> emptyList()
          current != null && current.pattern == PayPattern.MonthDays && current.days.size == 1 && isOwnPayday(current, first) -> current.days
          else -> listOf(first.day)
        }
        if (dayNumbers.size != 1) return OpResult("Which day of the month do you get paid?", true)
        anchor = null
      }
      else -> return OpResult("How often do you get paid: weekly, every other week, twice a month, or monthly?", true)
    }
    val amount = cents ?: current?.amountCents ?: return OpResult("About how much is each paycheck?", true)

    val item = ScheduledItem(current?.label ?: MAIN_PAY_LABEL, amount, dayNumbers, current?.earlierOnWeekend ?: true, kind, anchor, current?.id ?: 0)
    val writes = if (current == null) {
      listOf(BudgetWrite.AddSchedule(ScheduleRow(0, item.label, amount, dayNumbers.joinToString(","), item.earlierOnWeekend, kind.name, anchor?.toString(), null, today.toString())))
    } else {
      listOf(BudgetWrite.UpdatePaycheck(current.id, amount, dayNumbers.joinToString(","), kind, anchor), BudgetWrite.ClearPayCalendar(current.id))
    }
    val due = BudgetMath.nextOccurrence(item, today) ?: today
    return OpResult(OpReply("${item.label} is now ${money(amount)} ${book.cadence(item)}, next expected ${BudgetText.short(due)}"), writes)
  }

  /**
   * Whether a date is one of this schedule's own paydays as the pay form shows them: where a payday lands once it has
   * moved earlier for a weekend or a bank holiday, or a monthly one's usual day, which is the last day of a month too
   * short for it. Only a date the person changed is anything else, and only that moves the schedule. The pay calendar
   * doesn't count, since saving the schedule clears it. The PC's IsOwnPayday.
   */
  private fun isOwnPayday(pay: ScheduledItem, date: LocalDate): Boolean =
    BudgetMath.falls(pay.copy(dates = null), date) ||
      (pay.pattern == PayPattern.MonthDays && pay.days.size == 1 && BudgetMath.onDay(date.year, date.monthValue, pay.days[0]) == date)

  /** An irregular deposit, expected once. */
  fun addExpectedDeposit(name: String?, cents: Long?, at: LocalDate?): OpResult {
    if (cents == null || at == null) return OpResult("How much is coming, and on what date?", true)
    val label = name ?: "Deposit"
    return OpResult(
      OpReply("Expecting ${money(cents)} from $label on ${BudgetText.short(at)}"),
      listOf(BudgetWrite.AddSchedule(ScheduleRow(0, label, cents, "", false, PayPattern.Once.name, at.toString(), null, today.toString()))),
    )
  }

  /**
   * "I got paid" with no export yet. It raises checking through a typed row, which the real deposit replaces when
   * the PC imports it, so the money only counts once. The row carries the moment it was typed, so one typed on the day
   * checking's balance was set, after it was set, still counts, and stops counting when the balance is set again.
   */
  fun confirmPayTyped(cents: Long?): OpResult {
    val main = mainPaycheck()
    val rate = book.hourlyRate()
    val income = book.schedule().filter { it.amountCents > 0 }.map { item ->
      if (main != null && item.id == main.id && rate != null) PayEstimate.withEstimates(item, today.minusDays(BudgetMath.PAY_MATCH_DAYS.toLong()), BudgetMath.PAY_MATCH_DAYS * 2, rate, book.moneyNumbers(), book::shifts) else item
    }
    val match = income.mapNotNull { item -> BudgetMath.expectedNear(item, today, null)?.let { item to it } }
      .minByOrNull { (_, due) -> kotlin.math.abs(due.toEpochDay() - today.toEpochDay()) }
      ?: return OpResult("I don't see a paycheck expected around now. If it's other income, tell me where it came from.", true)
    val (item, due) = match
    if (book.payDeposits().any { it.label == item.label && it.dueOn == due }) {
      return OpResult("Your ${BudgetText.short(due)} ${item.label.lowercase()} is already counted")
    }
    val amount = cents ?: item.amountOn(due)
    val key = "typed|${item.label}|$due"
    return OpResult(
      OpReply("Got it, ${money(amount)} ${item.label.lowercase()} counted"),
      listOf(
        BudgetWrite.AddCheckingActivity(CheckingActivityRow(key, today.toString(), BudgetMath.typedPay(item.label, now.takeIf { it.date == today }), amount)),
        BudgetWrite.RecordDeposit(PayDepositRow(item.label, due.toString(), today.toString(), amount, key)),
      ),
    )
  }

  // ---- Bills ----

  /**
   * Adds a bill, or changes the one with this name. [howOften] is monthly, weekly, biweekly or once. [account] is a
   * card, or "checking" or "debit" for checking. With none given a new bill comes out of checking, and one being
   * changed stays on the card it has. Anything missing is asked for, and nothing is saved until it's all there.
   */
  fun setBill(name: String?, cents: Long?, howOften: String?, days: List<String>, at: LocalDate?, account: String?): OpResult {
    if (name.isNullOrBlank()) return OpResult("What's the bill called?", true)
    val label = name.trim()
    if (cents == null || cents <= 0) return OpResult("About how much is $label?", true)
    var anchor = at
    var dayNumbers = days.mapNotNull { it.takeIf { day -> digitsOnly.matches(day) }?.toIntOrNull() }.filter { it in 1..31 }.distinct()
    val often = howOften?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: if (dayNumbers.isNotEmpty() || anchor != null) BILL_MONTHLY else null
    val pattern: PayPattern
    when (often) {
      BILL_MONTHLY -> {
        pattern = PayPattern.MonthDays
        dayNumbers = dayNumbers.ifEmpty { anchor?.let { listOf(it.day) } ?: emptyList() }
        if (dayNumbers.isEmpty()) return OpResult("What day of the month is $label due?", true)
        anchor = null
      }
      BILL_WEEKLY, BILL_BIWEEKLY, BILL_ONCE -> {
        pattern = when (often) { BILL_WEEKLY -> PayPattern.Weekly; BILL_BIWEEKLY -> PayPattern.Biweekly; else -> PayPattern.Once }
        if (anchor == null) return OpResult("What date is $label next due?", true)
        dayNumbers = emptyList()
      }
      else -> return OpResult("How often is $label due: monthly, weekly, every other week, or once?", true)
    }

    val existing = book.bills().firstOrNull { same(it.label, label) }
    val named = account?.trim()
    var card: String? = if (named.isNullOrEmpty()) existing?.account else null
    if (!named.isNullOrEmpty() && !named.equals(BILL_FROM_CHECKING, ignoreCase = true) && !named.equals("debit", ignoreCase = true)) {
      val found = findAccount(named)
      if (found == null) {
        val cards = data.accounts.sortedWith(accountOrder).filter { it.kind == AccountKind.Card.name }.map { it.name }
        return OpResult(
          if (cards.isNotEmpty()) "Which card is $label charged to: ${cards.joinToString(", ")}, or checking?" else "I don't have a card called $named. Is $label paid from checking?",
          true,
        )
      }
      card = if (found.kind == AccountKind.Card.name) found.name else null
    }

    val item = ScheduledItem(existing?.label ?: label, -cents, dayNumbers, false, pattern, anchor, existing?.id ?: 0, account = card)
    val write =
      if (existing == null) BudgetWrite.AddSchedule(ScheduleRow(0, item.label, item.amountCents, dayNumbers.joinToString(","), false, pattern.name, anchor?.toString(), card, today.toString()))
      else BudgetWrite.UpdateBill(existing.id, item.amountCents, dayNumbers.joinToString(","), pattern, anchor, card)
    val next = BudgetMath.nextOccurrence(item, today)?.let { ", next due ${BudgetText.short(it)}" } ?: ""
    val on = card?.let { " on $it" } ?: ""
    return OpResult(OpReply("${item.label} is ${money(cents)} ${book.cadence(item)}$on$next"), listOf(write))
  }

  fun removeBill(name: String?): OpResult {
    val bills = book.bills()
    val match = if (name.isNullOrBlank()) null
    else bills.firstOrNull { same(it.label, name) } ?: bills.filter { it.label.contains(name.trim(), ignoreCase = true) }.take(2).singleOrNull()
    if (match == null) return OpResult(if (bills.isNotEmpty()) "Which bill: ${bills.joinToString(", ") { it.label }}?" else "There are no bills to remove.", true)
    return OpResult(OpReply("Removed ${match.label} from your bills"), listOf(BudgetWrite.DeleteBill(match.id)))
  }

  // ---- Savings goal ----

  /** Sets the goal, or changes the one there is, keeping the day it started. The date is optional. */
  fun setSavingsGoal(cents: Long?, by: LocalDate?): OpResult {
    if (cents == null || cents <= 0 || cents > MAX_GOAL_CENTS) return OpResult("How much do you want to save?", true)
    if (by != null && by <= today) return OpResult("What date do you want to reach it by? It needs to be after today.", true)
    val existing = book.savingsGoal()
    val setOn = existing?.setOn ?: today
    val start = existing?.startCents ?: SavingsPlan.savedBalance(book.currentAccounts(today))
    val values = linkedMapOf(
      BudgetBook.GOAL_CENTS_KEY to cents.toString(),
      BudgetBook.GOAL_BY_KEY to (by?.toString() ?: ""),
      BudgetBook.GOAL_SET_ON_KEY to setOn.toString(),
      BudgetBook.GOAL_START_KEY to start.toString(),
    )
    val after = BudgetBook(data.copy(preferences = data.preferences + values), zone, null)
    return OpResult(OpReply(after.describeSavingsGoal(today)), values.map { (key, value) -> BudgetWrite.SetPreference(key, value) })
  }

  fun clearSavingsGoal(): OpResult {
    if (book.savingsGoal() == null) return OpResult("There's no savings goal to remove.", true)
    return OpResult(
      OpReply("Removed your savings goal"),
      listOf(BudgetBook.GOAL_CENTS_KEY, BudgetBook.GOAL_BY_KEY, BudgetBook.GOAL_SET_ON_KEY, BudgetBook.GOAL_START_KEY).map { BudgetWrite.SetPreference(it, "") },
    )
  }

  // ---- Credit scores ----

  /** Logs a score as it was seen. The source and note are optional, and nothing is looked up. */
  fun addCreditScore(scoreText: String?, source: String?, at: LocalDate?, note: String?): OpResult {
    val score = scoreText?.trim()?.takeIf { digitsOnly.matches(it) }?.toIntOrNull()?.takeIf { it in LOWEST_SCORE..HIGHEST_SCORE }
      ?: return OpResult("What was the score? It's a number from $LOWEST_SCORE to $HIGHEST_SCORE.", true)
    val day = now.date
    val on = at ?: day
    if (on > day) return OpResult("That date hasn't come yet. What day did you see the score?", true)
    val earlier = data.creditScores.sortedWith(compareByDescending<CreditScoreRow> { it.onDate.take(10) }.thenByDescending { it.id }).take(50)
      .firstOrNull { LocalDate.parse(it.onDate.take(10)) <= on }
    val from = trimmed(source)
    val change = earlier?.let { ", ${scoreChange(score - it.score)} since ${BudgetText.short(LocalDate.parse(it.onDate.take(10)))}" } ?: ""
    val where = from?.let { " from $it" } ?: ""
    return OpResult(
      OpReply("Logged a credit score of $score$where on ${BudgetText.short(on)}$change"),
      listOf(BudgetWrite.AddCreditScore(on, score, from, trimmed(note), offsetMoment(now))),
    )
  }

  // ---- Questions ----

  /** "Can I afford this?": always an answer, so the form stays open for another amount. */
  fun checkAffordable(cents: Long?, card: String?): OpReply {
    val price = cents ?: return OpReply("How much is it?", true)
    val accounts = book.currentAccounts(today)
    val checking = accounts.firstOrNull { it.kind == AccountKind.Checking }
    val seen = checking?.let { account -> book.checkingExportThrough()?.takeIf { it > account.updatedOn } ?: account.updatedOn }
    val answer = AffordCheck.check(
      AffordRequest(
        price, today, checking, seen, book.forecastSchedule(today), accounts.filter { it.kind == AccountKind.Card }, book.payDeposits(), card,
        accounts.firstOrNull { it.kind == AccountKind.Cushion }, book.safeToSpend(today), book.savingsGoalStatus(today), book.moneyNumbers(),
      )
    )
    return OpReply(answer.text, true)
  }

  /** Look for patterns, on Spending review: what stands out in the last month of spending. */
  fun spendingPatterns(): List<String> {
    val month = today.withDayOfMonth(1)
    val recent = today.minusDays(31)
    return BudgetCoach.patterns(today, book.categories(), book.spending(if (recent < month) recent else month, today))
  }

  // ---- Helpers ----

  private fun mainPaycheck(): ScheduledItem? {
    val income = book.schedule().filter { it.amountCents > 0 && it.pattern != PayPattern.Once }
    return income.firstOrNull { it.label.contains("pay", ignoreCase = true) } ?: income.firstOrNull()
  }

  /** The merchant rule that covers a title, the longest first, as the PC's MatchCategory. */
  private fun matchCategory(title: String): String? {
    val lower = BudgetText.fold(title)
    return data.merchantRules.filter { MerchantName.ruleCovers(lower, it.match) }.maxByOrNull { it.match.length }?.category
  }

  private fun accountsNamed(name: String): List<AccountRow> = BudgetAccount.named(data.accounts.sortedWith(accountOrder), name) { it.name }

  /** The account a name means, or null when there's none, or more than one it could be. */
  private fun findAccount(name: String): AccountRow? = accountsNamed(name).singleOrNull()

  /** What's said when [findAccount] has none: which it could be, or that there isn't one. */
  private fun noAccount(name: String): OpResult {
    val several = accountsNamed(name)
    return OpResult(if (several.size > 1) "Which account: ${several.joinToString(", ") { it.name }}?" else "Couldn't update $name")
  }

  /** When a typed balance was set, kept only when it's set for today, since a time on another day means nothing. */
  private fun setMoment(): String? = if (now.date == today) offsetMoment(now) else null

  private fun offsetMoment(at: LocalDateTime): String = roundTripMoment(at, zone)

  private fun scoreChange(points: Int): String = when {
    points > 0 -> "up $points"
    points < 0 -> "down ${-points}"
    else -> "the same"
  }

  private fun trimmed(text: String?): String? = if (text.isNullOrBlank()) null else text.trim()

  private fun money(cents: Long): String = BudgetText.money(cents)

  companion object {
    const val MAIN_PAY_LABEL = "Paycheck"
    const val BILL_MONTHLY = "monthly"
    const val BILL_WEEKLY = "weekly"
    const val BILL_BIWEEKLY = "biweekly"
    const val BILL_ONCE = "once"

    /** The account that says a bill comes out of checking. Leaving the account out keeps a changed bill on its card. */
    const val BILL_FROM_CHECKING = "checking"
    const val LOWEST_SCORE = 300
    const val HIGHEST_SCORE = 850
    const val MAX_GOAL_CENTS = 100_000_000L

    /** How far back a typed purchase name is looked for. */
    const val TYPED_MATCH_LOOK_BACK_DAYS = 60L

    /** A card has room for three purchases beside the other two answers. */
    const val MAX_CARD_CANDIDATES = 3

    /** A whole merchant name found inside what was typed has to be this long, so "Deli" counts but "Ax" doesn't. */
    private const val MIN_WHOLE_NAME = 4

    /** Words between purchase names typed together, as in "lunch and groceries" or "Deli, Pizza". */
    private val NAME_SEPARATORS = arrayOf(" and ", ",", "&", "+", ";", " plus ")

    /** The purchase menu's entry, shown once anything is repaid on it (RepaymentWords.TakeBack). */
    const val TAKE_BACK_REPAYMENT = "Take back repayment"

    /** Said when the only money repaid on a purchase came from the payment app, which is taken back where it was answered. */
    const val NOTHING_RECORDED = "That was paid back with payment app money. To take it back, use Change under Answered lately on Overview."

    /** The menu entry that moves every purchase from a purchase's merchant, such as "Change category for every Uber". */
    fun everyLabel(title: String): String = "Change category for every ${MerchantName.clean(title)}"

    /** Said when Set a card limit is picked with no card yet. */
    const val NO_CARDS_FOR_LIMIT = "Add a credit card with Set a balance first, then set its limit."

    /** The PC's Wait list choice words. */
    const val BOUGHT = "bought"
    const val SKIPPED = "skipped"

    /** The share of other income set aside for taxes. */
    val FREELANCE_TAX_SHARE: Decimal = Decimal.parse("0.25")

    private val digitsOnly = Regex("\\d+")
    private val signedDigits = Regex("[+-]?\\d+")
    private val accountOrder = compareBy<AccountRow> { it.position }.thenBy { it.name }
    /** Local wall time as the PC writes a capture's or a wait's time: "2026-12-08T09:15:00". */
    fun wallTime(at: LocalDateTime): String = wallMoment(at)

    private fun same(left: String, right: String): Boolean = left.trim().equals(right.trim(), ignoreCase = true)

    /** The kinds of account a savings goal counts (SavingsPlan.isSavings), as their rows name them. */
    private val SAVINGS_KINDS = setOf(AccountKind.Savings.name, AccountKind.Cushion.name, AccountKind.Invested.name)

    /** Names as a sentence lists them: "Rent", "Rent and Gym", "Rent, Gym and Phone plan". */
    private fun listed(names: List<String>): String =
      if (names.size <= 1) names.joinToString("") else "${names.dropLast(1).joinToString(", ")} and ${names.last()}"

    /**
     * A form's money box, as the PC's ParseCents: "$1,250.50", "12" or "12.5" in cents, rounded half away from zero.
     * Anything else, or nothing, is null, and so is an amount past [Cents.MAX].
     */
    fun parseCents(text: String): Long? {
      val clean = text.trim().replace("$", "").replace(",", "")
      if (!Regex("\\d+\\.?\\d*|\\.\\d+").matches(clean)) return null
      return Cents.of(Decimal.parse(clean), RoundingMode.HALF_UP)
    }

    /** What a form says when a money box holds something that isn't an amount. */
    const val BAD_MONEY = "Try an amount like 12.50."
  }
}
