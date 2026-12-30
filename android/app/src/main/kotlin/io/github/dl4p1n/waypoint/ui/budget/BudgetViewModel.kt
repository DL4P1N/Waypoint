package io.github.dl4p1n.waypoint.ui.budget

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.budget.BudgetBar
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.budget.BudgetState
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.DateOrder
import io.github.dl4p1n.waypoint.budget.OpReply
import io.github.dl4p1n.waypoint.budget.OpResult
import io.github.dl4p1n.waypoint.budget.SpendingRow
import io.github.dl4p1n.waypoint.budget.StatementFile
import io.github.dl4p1n.waypoint.budget.StatementText
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Budget page on Android: the shared [BudgetModel] (its section and month, the search over purchases, and its
 * changes), kept for as long as the screen lives, and the one thing only Android does here, reading the bank files
 * picked with the system's file picker. [found] is a purchase Find anywhere opened, shown in its month with its category
 * open.
 */
class BudgetViewModel(store: BudgetStore, found: Long? = null) : ViewModel() {
  private val model = BudgetModel(store, viewModelScope, found)

  val state: StateFlow<BudgetState> = model.state

  /** Looks at the clock's day now, such as when the app comes back to the front after a night away. */
  fun checkDay() = model.checkDay()

  fun select(section: BudgetSection) = model.select(section)

  fun previousMonth() = model.previousMonth()

  /** No further than this month. */
  fun nextMonth() = model.nextMonth()

  /** Searching from another section means looking for a purchase, so it goes to Purchases. */
  fun search(text: String) = model.search(text)

  fun toggle(category: String) = model.toggle(category)

  fun closeBar() = model.closeBar()

  /** A change from a menu: what it said goes in the bar, replacing an earlier message and its Undo. */
  fun run(op: BudgetOps.() -> OpResult?) {
    model.run(op)
  }

  /** A form's save. Null closes nothing; an answer stays in the form. */
  suspend fun submit(op: BudgetOps.() -> OpResult?): OpReply? = model.submit(op)

  /** A question that changes nothing. */
  suspend fun <T> ask(question: BudgetOps.() -> T): T = model.ask(question)

  /** Says something in the bar, such as why a form can't open yet. */
  fun say(text: String) = model.say(text)

  /** A form closed after saving: its reply, and for a purchase just added, Undo to take it back. */
  fun formDone(reply: OpReply?) = model.formDone(reply)

  /** Delete from a purchase's menu, with Undo to put it back. */
  fun delete(row: SpendingRow) {
    model.delete(row)
  }

  /** The bar's Undo. */
  fun undo(bar: BudgetBar) {
    model.undo(bar)
  }

  /**
   * Bank files picked from the + menu, as the PC's Import card or bank CSV: read off the main thread, then imported by
   * the shared model, which says what came of it in the bar.
   */
  fun importFiles(uris: List<Uri>, resolver: ContentResolver) {
    if (uris.isEmpty()) return
    model.say(if (uris.size == 1) "Reading the file" else "Reading ${uris.size} files")
    viewModelScope.launch {
      val files = withContext(Dispatchers.IO) { uris.map { read(it, resolver) } }
      model.importFiles(files)
    }
  }

  /** The answer about a bank file whose dates read both ways, or null to leave that file out. */
  fun answerDates(order: DateOrder?) {
    model.answerDates(order)
  }

  /** The answer about a card file's row, whether it's a purchase or a refund, or null to leave that file out. */
  fun answerMinus(purchase: Boolean?) {
    model.answerMinus(purchase)
  }

  /** Look for patterns, on Spending review. */
  fun lookForPatterns() {
    model.lookForPatterns()
  }

  /** A picked file's text, or why it can't be read. Over [StatementText.MAX_BYTES] it stops reading. Nothing in it is logged. */
  private fun read(uri: Uri, resolver: ContentResolver): StatementFile {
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
          if (out.size() > StatementText.MAX_BYTES) return StatementFile(null, StatementText.tooBig(name))
        }
        out.toByteArray()
      } ?: return StatementFile.unreadable(name)
      StatementFile.read(name, bytes)
    } catch (_: IOException) {
      StatementFile.unreadable(name)
    } catch (_: SecurityException) {
      StatementFile.unreadable(name)
    }
  }
}
