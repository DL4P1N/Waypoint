package io.github.dl4p1n.waypoint.budget

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** The PC's left column on the Budget page, in its order, with each one's title over the page. */
enum class BudgetSection(val label: String, val title: String) {
  Overview("Overview", "Budget"),
  Balances("Balances", "Balances"),
  Purchases("Purchases", "Purchases"),
  Payday("Until payday", "Until payday"),
  Review("Spending review", "Spending review"),
  Summary("Monthly summary", "Monthly summary"),
  Waiting("Waiting purchases", "Waiting purchases");

  /** The month switcher shows only where the month changes what's on the page. */
  val hasMonth: Boolean get() = this == Balances || this == Purchases || this == Summary

  /** Waiting purchases carries a count, so it's seen from any section. */
  fun label(waiting: Int): String = if (this == Waiting && waiting > 0) "$label  ·  $waiting" else label
}

/** The message at the top of the page, with Undo when the change can be taken back. */
class BudgetBar(val text: String, val undo: (suspend () -> Unit)? = null)

/** What the Budget page shows. [today] and [now] are when [page] was read. */
data class BudgetState(
  val section: BudgetSection = BudgetSection.Overview,
  val month: LocalDate,
  val today: LocalDate,
  val now: LocalDateTime,
  val search: String = "",
  val expanded: Set<String> = emptySet(),
  val page: BudgetPage = BudgetPage.EMPTY,
  val loaded: Boolean = false,
  val bar: BudgetBar? = null,
  val patterns: List<String>? = null,
  /** A bank file being imported whose dates read both ways, asked about before anything goes in ([BudgetModel.answerDates]). */
  val unclearDates: DateOrderUnclear? = null,
  /** A card file being imported that doesn't show whether its amounts are purchases or refunds, asked about the same way ([BudgetModel.answerMinus]). */
  val unclearMinus: MinusUnclear? = null,
) {
  /**
   * The month's categories with the purchases the search box matches, as the Purchases section lists them; with
   * nothing typed, every category that has purchases.
   */
  val shownPurchases: List<Pair<CategoryDetail, List<SpendingRow>>>
    get() {
      val words = search.trim()
      return page.month.map { detail -> detail to detail.rows.filter { PurchaseSearch.matches(it, words) } }.filter { it.second.isNotEmpty() }
    }

  /** Whether a category's purchases show: while searching, or once it's been opened. */
  fun isOpen(category: String): Boolean = search.trim().isNotEmpty() || category in expanded

  /** No further than this month. */
  val canGoForward: Boolean get() = month < today.withDayOfMonth(1)
}

/**
 * The Budget page's screen logic with no UI in it, the Android app's BudgetViewModel: its section and month, the
 * search over purchases, and its changes. The page is read again whenever the budget changes, here or by sync, and
 * when the day turns (looked at every [dayCheckMs], and at once on [checkDay]); a page on the month that just ended
 * moves on to the new one. [found] is a purchase Find anywhere opened, shown in its month with its category open.
 * Work runs in [scope], which the screen's owner keeps for as long as the screen lives.
 */
class BudgetModel(private val store: BudgetStore, private val scope: CoroutineScope, found: Long? = null, private val dayCheckMs: Long = DAY_CHECK_MS) {
  private val ui: MutableStateFlow<BudgetState>
  private val dayChecks = MutableStateFlow(0)

  init {
    val at = store.now()
    ui = MutableStateFlow(BudgetState(month = at.date.withDayOfMonth(1), today = at.date, now = at))
    // The day the page is read for: set only after the month has moved on, so no page is read for the old month on the new day.
    val today = MutableStateFlow(at.date)
    scope.launch {
      days().collect { day ->
        val old = today.value
        // Still on the month the old day was in: the page follows the day into its month.
        if (day != old) ui.update { if (it.month == old.withDayOfMonth(1)) it.copy(month = day.withDayOfMonth(1)) else it }
        today.value = day
      }
    }
    scope.launch {
      combine(store.observe(), ui.map { it.month }.distinctUntilChanged(), today) { data, month, _ ->
          val now = store.now()
          // A row the page can't read (one synced in with a period or kind this phone doesn't know, say) leaves the
          // last page up instead of ending the app: the next change reads it again.
          Triple(runCatching { BudgetPage.read(data, month, now.date, store.zone, now) }.getOrNull(), now, month)
        }
        .flowOn(Dispatchers.Default)
        .collect { (page, now, month) ->
          ui.update { if (it.month == month) it.copy(page = page ?: it.page, today = now.date, now = now, loaded = true) else it }
        }
    }
    if (found != null) showPurchase(found)
  }

  val state: StateFlow<BudgetState> = ui.asStateFlow()

  /** The clock's day, now and after each tick or [checkDay], once per day. */
  private fun days(): Flow<LocalDate> =
    merge(
        flow {
          while (true) {
            emit(Unit)
            delay(dayCheckMs)
          }
        },
        dayChecks.map {},
      )
      .map { store.now().date }
      .distinctUntilChanged()

  /** Looks at the clock's day now, such as when the app comes back to the front after a night away. */
  fun checkDay() {
    dayChecks.update { it + 1 }
  }

  /**
   * A purchase Find anywhere opened, for a screen that keeps one model as long as the app runs (the iPhone's): Purchases
   * in its month, with its category open and the search cleared. Nothing changes when it isn't counted any more.
   */
  fun showPurchase(found: Long): Job =
    scope.launch {
      store.place(found)?.let { place ->
        ui.update {
          val sameMonth = it.month == place.month
          it.copy(section = BudgetSection.Purchases, month = place.month, expanded = setOf(place.category), search = "", loaded = it.loaded && sameMonth)
        }
      }
    }

  fun select(section: BudgetSection) = ui.update { it.copy(section = section) }

  fun previousMonth() = ui.update { it.copy(month = it.month.minusMonths(1)) }

  /** No further than this month. */
  fun nextMonth() = ui.update { if (it.canGoForward) it.copy(month = it.month.plusMonths(1)) else it }

  /** Searching from another section means looking for a purchase, so it goes to Purchases. */
  fun search(text: String) = ui.update { it.copy(search = text, section = if (text.isNotBlank()) BudgetSection.Purchases else it.section) }

  fun toggle(category: String) = ui.update { it.copy(expanded = if (category in it.expanded) it.expanded - category else it.expanded + category) }

  fun closeBar() = ui.update { it.copy(bar = null) }

  /**
   * A change from a menu: what it said goes in the bar, replacing an earlier message and its Undo. One that can be
   * taken back, such as Take back repayment, brings its own Undo.
   */
  fun run(op: BudgetOps.() -> OpResult?): Job = scope.launch { show(store.change(op)) }

  /** A form's save. Null closes nothing; an answer stays in the form. */
  suspend fun submit(op: BudgetOps.() -> OpResult?): OpReply? = store.change(op)

  /** A question that changes nothing. */
  suspend fun <T> ask(question: BudgetOps.() -> T): T = store.ask(question)

  /** Says something in the bar, such as why a form can't open yet. */
  fun say(text: String) = show(text)

  /** A form closed after saving: its reply, and Undo for a purchase just added or a change that says how to take it back. */
  fun formDone(reply: OpReply?) {
    val added = reply?.itemId
    if (added == null) {
      show(reply)
      return
    }
    ui.update { state -> state.copy(bar = BudgetBar(reply.text.ifEmpty { "Added it" }) { show(store.change { takeBack(added) }?.text) }) }
  }

  /** Delete from a purchase's menu, with Undo to put it back. */
  fun delete(row: SpendingRow): Job =
    scope.launch {
      val reply = store.change { deletePurchase(row.id) }
      if (reply == null) {
        show("That purchase is already gone")
      } else {
        ui.update {
          it.copy(
            bar =
              BudgetBar(reply.text) {
                store.change { undoDeletePurchase(row.id) }
                closeBar()
              }
          )
        }
      }
    }

  /** The bar's Undo. */
  fun undo(bar: BudgetBar): Job? {
    val undo = bar.undo ?: return null
    ui.update { it.copy(bar = null) }
    return scope.launch { undo() }
  }

  /**
   * Bank files picked from the + menu, as the PC's Import card or bank CSV, already read ([StatementFile.read]):
   * imported, and what came of it said in the bar. When it brought payment app money to ask about, Overview shows the
   * questions; otherwise, when purchases were added, Purchases shows them, as the PC does. A file whose dates read both
   * ways is asked about first ([BudgetState.unclearDates]), and so is a card file that doesn't show whether its amounts
   * are purchases or refunds ([BudgetState.unclearMinus]).
   */
  fun importFiles(files: List<StatementFile>): Job? {
    if (files.isEmpty()) return null
    show(if (files.size == 1) "Reading the file" else "Reading ${files.size} files")
    return importNow(files, emptyMap(), emptyMap())
  }

  /** The files waiting on an answer, the answers so far, and which file is asked about. */
  private class Waiting(val files: List<StatementFile>, val orders: Map<Int, DateOrder?>, val minus: Map<Int, MinusIs?>, val index: Int, val asked: MinusUnclear? = null)

  private var waiting: Waiting? = null

  /** The answer about the file in [BudgetState.unclearDates], or null to leave that file out. The import goes on with it. */
  fun answerDates(order: DateOrder?): Job? {
    val asked = waiting ?: return null
    waiting = null
    ui.update { it.copy(unclearDates = null, unclearMinus = null) }
    return importNow(asked.files, asked.orders + (asked.index to order), asked.minus)
  }

  /**
   * The answer about the row in [BudgetState.unclearMinus]: whether it's a purchase, or null to leave that file out.
   * The import goes on with it.
   */
  fun answerMinus(purchase: Boolean?): Job? {
    val asked = waiting ?: return null
    val row = asked.asked ?: return null
    waiting = null
    ui.update { it.copy(unclearDates = null, unclearMinus = null) }
    return importNow(asked.files, asked.orders, asked.minus + (asked.index to purchase?.let(row::whenIt)))
  }

  private fun importNow(files: List<StatementFile>, orders: Map<Int, DateOrder?>, minus: Map<Int, MinusIs?> = emptyMap()): Job =
    scope.launch {
      val done = withContext(Dispatchers.Default) { store.importStatements(files, orders, minus) }
      if (done.unclear != null) {
        waiting = Waiting(files, orders, minus, done.unclear.index, done.unclear.minus)
        ui.update { it.copy(unclearDates = done.unclear.dates, unclearMinus = done.unclear.minus, bar = null) }
        return@launch
      }
      val section =
        when {
          done.questions > 0 -> BudgetSection.Overview
          done.reply.startsWith("Added ") -> BudgetSection.Purchases
          else -> null
        }
      ui.update { it.copy(bar = BudgetBar(done.reply), section = section ?: it.section) }
    }

  /** Look for patterns, on Spending review. */
  fun lookForPatterns(): Job = scope.launch { ui.update { it.copy(patterns = store.ask { spendingPatterns() }) } }

  private fun show(text: String?) = ui.update { it.copy(bar = if (text.isNullOrBlank()) null else BudgetBar(text)) }

  /** What a change said, with Undo when it says how to take it back ([OpReply.undo]). */
  private fun show(reply: OpReply?) {
    val undo = reply?.undo
    if (reply == null || undo == null || reply.text.isBlank()) return show(reply?.text)
    ui.update { it.copy(bar = BudgetBar(reply.text) { show(store.change(undo)?.text) }) }
  }

  companion object {
    /** How often the day is looked at while the page is kept. */
    const val DAY_CHECK_MS = 60_000L
  }
}
