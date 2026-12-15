package io.github.dl4p1n.waypoint.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.data.HistoryRepository
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Which view History was last left on, remembered as the PC remembers it. */
interface HistoryPrefs {
  var view: String?
}

data class HistoryUiState(
  val filter: HistoryFilter = HistoryFilter.All,
  val search: String = "",
  val rows: List<HistoryRow> = emptyList(),
  val loaded: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(private val history: HistoryRepository, private val prefs: HistoryPrefs) : ViewModel() {
  private val filter = MutableStateFlow(HistoryFilter.find(prefs.view))
  private val search = MutableStateFlow("")
  private val bar = Channel<UiMessage>(Channel.BUFFERED)

  val state: StateFlow<HistoryUiState> =
    combine(filter, search) { view, words -> view to words }
      .flatMapLatest { (view, words) -> history.observe(view, words).map { HistoryUiState(view, words, it, loaded = true) } }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUiState(filter.value))

  /** The page's own Undo bar, as on the PC. */
  val messages: Flow<UiMessage> = bar.receiveAsFlow()

  /** What's typed, shown at once while the rows catch up. */
  val searchText: StateFlow<String> = search

  fun pick(view: HistoryFilter) {
    prefs.view = view.name
    filter.value = view
  }

  /** From Find anywhere: everything in force, searched for [words], without changing the view kept for next time. */
  fun showFound(words: String) {
    filter.value = HistoryFilter.All
    search.value = words
  }

  fun search(words: String) {
    search.value = words
  }

  /** Unchecking a row, or its menu's Reopen: the item goes back on To do. */
  fun reopen(row: HistoryRow) = viewModelScope.launch { history.reopen(row) }

  /** Takes the item out of History, and off To do if it's still there, with Undo. */
  fun delete(row: HistoryRow) =
    viewModelScope.launch {
      val deleted = history.delete(row) ?: return@launch
      say(UiMessage(Messages.deleted(row.title)) { history.undoDelete(deleted) })
    }

  fun say(message: UiMessage) {
    bar.trySend(message)
  }

  fun undo(message: UiMessage) {
    val undo = message.undo ?: return
    viewModelScope.launch { undo() }
  }
}
