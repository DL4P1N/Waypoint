package io.github.dl4p1n.waypoint.composeapp.waiting

import io.github.dl4p1n.waypoint.todo.TodoBar
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** Everything Waiting on shows: every open wait, soonest follow-up first, split into due and later. */
data class WaitingState(
  val loaded: Boolean = false,
  val today: LocalDate? = null,
  val waits: List<Waiting> = emptyList(),
  val bar: TodoBar? = null,
) {
  /** The waits whose follow-up day came (or who wrote back, on the PC): worth a nudge now. */
  val due: List<Waiting> get() = today?.let { day -> waits.filter { it.isDue(day) } } ?: emptyList()

  /** The rest, still quiet until their day. */
  val later: List<Waiting> get() = today?.let { day -> waits.filterNot { it.isDue(day) } } ?: waits

  /** By item id, for To do's rows and menu. */
  val byItem: Map<Long, Waiting> get() = waits.associateBy { it.itemId }

  /** "2 waiting  ·  1 to follow up", or the PC's words when there are none. */
  val summary: String
    get() =
      when {
        waits.isEmpty() -> WaitingOn.NOBODY
        due.isEmpty() -> "${waits.size} waiting  ·  nothing to follow up yet"
        else -> "${waits.size} waiting  ·  ${due.size} to follow up"
      }
}

/**
 * Waiting on's screen logic for the iPhone, on the shared [WaitingStore], as the Android app's TodoViewModel does it:
 * mark an item waiting, Still waiting, Not waiting anymore, each followed by the bar saying what happened. The same
 * model serves the Waiting on page and To do's row menu, so both read the same waits.
 */
class WaitingModel(private val store: WaitingStore, private val scope: CoroutineScope, private val today: () -> LocalDate) {
  private val bar = MutableStateFlow<TodoBar?>(null)

  // The day the waits were last read for. A new one has them read again, though no wait changed (see TodoModel).
  private val checkedDay = MutableStateFlow(today.invoke())

  val state: StateFlow<WaitingState> =
    combine(store.observeList(), bar, checkedDay) { waits, bar, _ -> WaitingState(loaded = true, today = today(), waits = waits, bar = bar) }
      .stateIn(scope, SharingStarted.Eagerly, WaitingState())

  /** Looks at the phone's date now, so a follow-up day that has come is due after a night in the back. */
  fun checkDay() {
    checkedDay.value = today()
  }

  fun today(): LocalDate = today.invoke()

  /** Waiting on someone... saved, as on Android ("Waiting on Prof. Quill"). Returns what's wrong, or null once it's saved. */
  suspend fun mark(itemId: Long, who: String, followUp: LocalDate?, email: String?): String? {
    val problem = store.mark(itemId, who, followUp, email)
    if (problem == null) say("Waiting on ${who.trim()}")
    return problem
  }

  /** Still waiting: checks back again on [until], or in a few days. */
  fun stillWaiting(itemId: Long, until: LocalDate?) {
    scope.launch { say(store.stillWaiting(itemId, until)) }
  }

  /** Not waiting anymore: the item stays on To do and its nudge goes. */
  fun stop(itemId: Long) {
    scope.launch { store.stop(itemId)?.let { say(WaitingOn.stopped(it.who)) } }
  }

  /** Follow up on a wait that's due: its draft is on the clipboard, so one planned for after their reply goes. */
  fun followedUp(itemId: Long) {
    scope.launch { store.followedUp(itemId) }
  }

  /** What Copy follow-up draft says once the draft is on the clipboard. */
  fun copied(waiting: Waiting) = say(WaitingOn.copied(waiting.who))

  fun closeBar() {
    bar.value = null
  }

  private fun say(text: String) {
    bar.value = TodoBar(text)
  }
}
