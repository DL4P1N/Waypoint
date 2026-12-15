package io.github.dl4p1n.waypoint.composeapp.history

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryStore
import io.github.dl4p1n.waypoint.history.HistoryView
import io.github.dl4p1n.waypoint.todo.TodoBar
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What History shows: the view picked, the words searched for, its rows, and the bar after a change. */
data class HistoryState(
  val filter: HistoryFilter = HistoryFilter.All,
  val search: String = "",
  val rows: List<HistoryRow> = emptyList(),
  val loaded: Boolean = false,
  val bar: TodoBar? = null,
)

/**
 * History's screen logic for the iPhone, on the shared [HistoryStore], as the Android app's HistoryViewModel: the
 * view, the search, putting a row back on To do, and Delete with Undo. The search box follows typing at once
 * ([searchText]) while the rows catch up. With [prefs], the view picked is kept between launches under Android's key
 * (HistoryView); a search from Find doesn't change it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryModel(private val store: HistoryStore, private val scope: CoroutineScope, private val prefs: KeyValues? = null) {
  private val filter = MutableStateFlow(prefs?.let(HistoryView::read) ?: HistoryFilter.All)
  private val search = MutableStateFlow("")
  private val bar = MutableStateFlow<TodoBar?>(null)

  private val shown =
    combine(filter, search) { view, words -> view to words }
      .flatMapLatest { (view, words) -> store.observe(view, words).map { HistoryState(view, words, it, loaded = true) } }

  val state: StateFlow<HistoryState> =
    combine(shown, bar) { page, bar -> page.copy(bar = bar) }.stateIn(scope, SharingStarted.Eagerly, HistoryState(filter.value))

  val searchText: StateFlow<String> = search

  fun pick(view: HistoryFilter) {
    prefs?.let { HistoryView.save(it, view) }
    filter.value = view
  }

  fun search(words: String) {
    search.value = words
  }

  /** From Find: everything in force, searched for [words]. */
  fun showFound(words: String) {
    filter.value = HistoryFilter.All
    search.value = words
  }

  /** Unchecking a row, or its menu's Reopen: the item goes back on To do, and the bar says so. */
  fun reopen(row: HistoryRow) {
    scope.launch { if (store.reopen(row)) say(TodoWords.reopened(row.title)) }
  }

  /** Takes the item out of History, and off To do if it's still there, with Undo. */
  fun delete(row: HistoryRow) {
    scope.launch {
      val deleted = store.delete(row) ?: return@launch
      say(TodoWords.deleted(row.title)) { store.undoDelete(deleted) }
    }
  }

  /** What Copy title says, once it's on the clipboard. */
  fun copied(row: HistoryRow) = say("Copied ${row.title}")

  /** The bar's Undo: takes back the change it was about, once. */
  fun undo() {
    val undo = bar.value?.undo ?: return
    bar.value = null
    scope.launch { undo() }
  }

  fun closeBar() {
    bar.value = null
  }

  private fun say(text: String, undo: (suspend () -> Unit)? = null) {
    bar.value = TodoBar(text, undo)
  }
}
