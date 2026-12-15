package io.github.dl4p1n.waypoint.composeapp.find

import io.github.dl4p1n.waypoint.find.FindAnywhere
import io.github.dl4p1n.waypoint.find.FindStore
import io.github.dl4p1n.waypoint.find.FoundThing
import kotlinx.coroutines.CoroutineScope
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

/** What Find shows: the words in the box, what they found, and the line over the results. */
data class FindState(val text: String = "", val found: List<FoundThing> = emptyList(), val hint: String = "")

/**
 * Find anywhere's search for the iPhone, as the Android app's FindViewModel: it runs once typing pauses for a
 * moment, every page read as it is now through the shared [FindStore], and a search for words typed over since is
 * dropped. The phone has no Budget yet, so purchases aren't searched.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class FindModel(private val store: FindStore, private val scope: CoroutineScope) {
  private val text = MutableStateFlow("")

  /** Bumped to search the same words again. */
  private val again = MutableStateFlow(0)

  private val results: StateFlow<Pair<String, List<FoundThing>>> =
    combine(text, again) { words, _ -> words }
      .debounce(TYPING_PAUSE_MS).mapLatest { words -> words to look(words) }.stateIn(scope, SharingStarted.Eagerly, "" to emptyList())

  /** The box follows typing at once; the results and their line catch up once the search for those words is done. */
  val state: StateFlow<FindState> =
    combine(text, results) { typed, (searched, found) -> FindState(typed, found, FindAnywhere.hint(searched, found.size, store.hasBudget)) }
      .stateIn(scope, SharingStarted.Eagerly, FindState(hint = FindAnywhere.startHint(store.hasBudget)))

  val hasBudget: Boolean get() = store.hasBudget

  fun type(words: String) {
    text.value = words
  }

  /** Searches the same words again, so a page changed since (a row checked off, a note added) shows as it is now. */
  fun refresh() {
    if (text.value.trim().length >= FindAnywhere.MIN_LENGTH) again.value += 1
  }

  /** The keyboard's search key: searches now for what's in the box, then opens the first thing found. */
  fun first(open: (FoundThing) -> Unit) {
    val words = text.value
    scope.launch {
      val found = if (results.value.first == words) results.value.second else look(words)
      found.firstOrNull()?.let(open)
    }
  }

  private suspend fun look(words: String): List<FoundThing> = if (words.trim().length < FindAnywhere.MIN_LENGTH) emptyList() else store.look(words).found

  companion object {
    /** The PC waits this long after the last key before searching. */
    const val TYPING_PAUSE_MS = 200L
  }
}
