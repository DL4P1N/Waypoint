package io.github.dl4p1n.waypoint.ui.find

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.find.FindAnywhere
import io.github.dl4p1n.waypoint.core.find.FindData
import io.github.dl4p1n.waypoint.core.find.FoundThing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Find anywhere shows: the words in the box, what they found, and the line over the results. */
data class FindUiState(val text: String = "", val found: List<FoundThing> = emptyList(), val hint: String = "")

/**
 * Find anywhere's search. It runs once typing pauses for a moment, off the main thread, since every page is read for
 * it, and a search for words typed over since is dropped. [read] gives each page's data as it is now.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class FindViewModel(private val read: suspend () -> FindData, val hasBudget: Boolean) : ViewModel() {
  private val text = MutableStateFlow("")

  private val results: StateFlow<Pair<String, List<FoundThing>>> =
    text
      .debounce(TYPING_PAUSE_MS)
      .mapLatest { words -> words to look(words) }
      .stateIn(viewModelScope, SharingStarted.Eagerly, "" to emptyList())

  /** The box follows typing at once; the results and their line catch up once the search for those words is done. */
  val state: StateFlow<FindUiState> =
    combine(text, results) { typed, (searched, found) ->
      FindUiState(typed, found, FindAnywhere.hint(searched, found.size, hasBudget))
    }
      .stateIn(viewModelScope, SharingStarted.Eagerly, FindUiState(hint = FindAnywhere.startHint(hasBudget)))

  fun type(words: String) {
    text.value = words
  }

  /** The keyboard's search key: searches now for what's in the box, then opens the first thing found. */
  fun first(open: (FoundThing) -> Unit) {
    val words = text.value
    viewModelScope.launch {
      val found = if (results.value.first == words) results.value.second else look(words)
      found.firstOrNull()?.let(open)
    }
  }

  private suspend fun look(words: String): List<FoundThing> =
    if (words.trim().length < FindAnywhere.MIN_LENGTH) emptyList() else withContext(Dispatchers.IO) { FindAnywhere.look(words, read()).found }

  companion object {
    /** The PC waits this long after the last key before searching. */
    const val TYPING_PAUSE_MS = 200L
  }
}
