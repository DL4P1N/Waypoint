package io.github.dl4p1n.waypoint.ui.budget

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.budget.BudgetLinks
import io.github.dl4p1n.waypoint.core.budget.StatementText
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.withContext
import io.github.dl4p1n.waypoint.core.budget.BudgetOps
import io.github.dl4p1n.waypoint.core.budget.BudgetPage
import io.github.dl4p1n.waypoint.core.budget.OpReply
import io.github.dl4p1n.waypoint.core.budget.OpResult
import io.github.dl4p1n.waypoint.core.budget.SpendingRow
import io.github.dl4p1n.waypoint.data.budget.BudgetRepository
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
data class BudgetBar(val text: String, val undo: (suspend () -> Unit)? = null)

/** What the Budget page shows. [today] and [now] are when [page] was read. */
data class BudgetUiState(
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
)

/**
 * The Budget page: its section and month, the search over purchases, and its changes. The page is read again
 * whenever the budget changes, here or by sync. [found] is a purchase Find anywhere opened, shown in its month with
 * its category open.
 */
class BudgetViewModel(private val repo: BudgetRepository, found: Long? = null) : ViewModel() {
  private val ui: MutableStateFlow<BudgetUiState>

  init {
    val at = repo.now()
    ui = MutableStateFlow(BudgetUiState(month = at.toLocalDate().withDayOfMonth(1), today = at.toLocalDate(), now = at))
    viewModelScope.launch {
      combine(repo.observe(), ui.map { it.month }.distinctUntilChanged()) { data, month ->
        val now = repo.now()
        Triple(BudgetPage.read(data, month, now.toLocalDate(), repo.zone, now), now, month)
      }
        .flowOn(Dispatchers.Default)
        .collect { (page, now, month) ->
          ui.update { if (it.month == month) it.copy(page = page, today = now.toLocalDate(), now = now, loaded = true) else it }
        }
    }
    if (found != null) {
      viewModelScope.launch {
        BudgetLinks.place(repo.snapshot(), found, repo.zone)?.let { place ->
          ui.update { it.copy(section = BudgetSection.Purchases, month = place.month, expanded = setOf(place.category), loaded = false) }
        }
      }
    }
  }

  val state: StateFlow<BudgetUiState> = ui.asStateFlow()

  fun select(section: BudgetSection) = ui.update { it.copy(section = section) }

  fun previousMonth() = ui.update { it.copy(month = it.month.minusMonths(1)) }

  /** No further than this month. */
  fun nextMonth() = ui.update { if (it.month < it.today.withDayOfMonth(1)) it.copy(month = it.month.plusMonths(1)) else it }

  /** Searching from another section means looking for a purchase, so it goes to Purchases. */
  fun search(text: String) = ui.update { it.copy(search = text, section = if (text.isNotBlank()) BudgetSection.Purchases else it.section) }

  fun toggle(category: String) = ui.update { it.copy(expanded = if (category in it.expanded) it.expanded - category else it.expanded + category) }

  fun closeBar() = ui.update { it.copy(bar = null) }

  /** A change from a menu: what it said goes in the bar, replacing an earlier message and its Undo. */
  fun run(op: BudgetOps.() -> OpResult?) {
    viewModelScope.launch { show(repo.change(op)?.text) }
  }

  /** A form's save. Null closes nothing; an answer stays in the form. */
  suspend fun submit(op: BudgetOps.() -> OpResult?): OpReply? = repo.change(op)

  /** A question that changes nothing. */
  suspend fun <T> ask(question: BudgetOps.() -> T): T = repo.ask(question)

  /** Says something in the bar, such as why a form can't open yet. */
  fun say(text: String) = show(text)

  /** A form closed after saving: its reply, and for a purchase just added, Undo to take it back. */
  fun formDone(reply: OpReply?) {
    val added = reply?.itemId
    if (added == null) {
      show(reply?.text)
      return
    }
    ui.update { state ->
      state.copy(bar = BudgetBar(reply.text.ifEmpty { "Added it" }) { show(repo.change { takeBack(added) }?.text) })
    }
  }

  /** Delete from a purchase's menu, with Undo to put it back. */
  fun delete(row: SpendingRow) {
    viewModelScope.launch {
      val reply = repo.change { deletePurchase(row.id) }
      if (reply == null) {
        show("That purchase is already gone")
      } else {
        ui.update { it.copy(bar = BudgetBar(reply.text) { repo.change { undoDeletePurchase(row.id) }; closeBar() }) }
      }
    }
  }

  /** The bar's Undo. */
  fun undo(bar: BudgetBar) {
    val undo = bar.undo ?: return
    ui.update { it.copy(bar = null) }
    viewModelScope.launch { undo() }
  }

  /**
   * Bank files picked from the + menu, as the PC's Import card or bank CSV: read off the main thread, imported, and
   * what came of it said in the bar. When it brought payment app money to ask about, Overview shows the questions;
   * otherwise, when purchases were added, Purchases shows them, as the PC does.
   */
  fun importFiles(uris: List<Uri>, resolver: ContentResolver) {
    if (uris.isEmpty()) return
    show(if (uris.size == 1) "Reading the file" else "Reading ${uris.size} files")
    viewModelScope.launch {
      val files = withContext(Dispatchers.IO) { uris.map { read(it, resolver) } }
      val done = withContext(Dispatchers.Default) { repo.importStatements(files) }
      val section = when {
        done.questions > 0 -> BudgetSection.Overview
        done.reply.startsWith("Added ") -> BudgetSection.Purchases
        else -> null
      }
      ui.update { it.copy(bar = BudgetBar(done.reply), section = section ?: it.section) }
    }
  }

  /** A picked file's text, or why it can't be read. Nothing in it is logged. */
  private fun read(uri: Uri, resolver: ContentResolver): BudgetRepository.StatementFile {
    val name = runCatching {
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "That file"
    return try {
      val bytes = resolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
          val count = stream.read(buffer)
          if (count < 0) break
          out.write(buffer, 0, count)
          if (out.size() > StatementText.MAX_BYTES) return BudgetRepository.StatementFile(null, StatementText.tooBig(name))
        }
        out.toByteArray()
      } ?: return BudgetRepository.StatementFile(null, "$name couldn't be opened.")
      BudgetRepository.StatementFile(StatementText.decode(bytes))
    } catch (_: IOException) {
      BudgetRepository.StatementFile(null, "$name couldn't be opened.")
    } catch (_: SecurityException) {
      BudgetRepository.StatementFile(null, "$name couldn't be opened.")
    }
  }

  /** Look for patterns, on Spending review. */
  fun lookForPatterns() {
    viewModelScope.launch { ui.update { it.copy(patterns = repo.ask { spendingPatterns() }) } }
  }

  private fun show(text: String?) = ui.update { it.copy(bar = if (text.isNullOrBlank()) null else BudgetBar(text)) }
}
