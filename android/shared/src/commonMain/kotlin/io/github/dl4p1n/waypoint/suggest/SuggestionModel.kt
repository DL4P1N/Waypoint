package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.sessions.Activation
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.sessions.SessionStatus
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The suggestion at the top of To do and the energy buttons, with no UI in it, as the Android app's SuggestionViewModel
 * and the PC's TodayView.Cards: one pick and why, Start and Not now, then Start, I have 15 minutes and Low energy.
 * Everything is worked out on the phone from the typed items' dates and steps and what's been learned, so it's instant
 * and works offline. It steps aside while a session is going, whose card ([sessions]) is there instead, and during the
 * bedtime wind-down. What a button
 * has to say goes to [say], the page's own bar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionModel(
  private val todo: TodoStore,
  private val store: SuggestionStore,
  private val sessions: SessionModel,
  private val around: SuggestionAround,
  private val scope: CoroutineScope,
  private val say: (String) -> Unit = {},
  private val tickMillis: Long = 60_000L,
) {
  private val refreshes = MutableStateFlow(0)
  private val ticks = flow {
    while (true) {
      emit(Unit)
      if (tickMillis > 0) delay(tickMillis) else awaitCancellation()
    }
  }

  /**
   * What shows, or null until it's been worked out: again when an item or the session changes, every minute (a class
   * ends, a snooze window runs out), and after Not now or coming back to To do. Only while something is watching.
   */
  val state: StateFlow<Suggestion?> =
    combine(todo.observe(), sessions.state, ticks, refreshes, around.changes()) { items, session, _, _, _ -> items to (session.session?.status == SessionStatus.Active) }
      .mapLatest { (items, going) ->
        val now = todo.now()
        SuggestionCard.shown(
          items.map { it.toSuggestItem() },
          now,
          store.skipped(now),
          store.declined(now),
          store.habits(now),
          sessionGoing = going,
          others = around.busy(now),
          quiet = around.quiet(now.date),
          windingDown = around.windingDown(now),
        )
      }
      .stateIn(scope, SharingStarted.WhileSubscribed(STAYS_MILLIS), null)

  /** The last thing said, so pressing a button that finds nothing twice doesn't say it twice. */
  private var lastSaid: String? = null

  /** Coming back to To do: the time has moved on, and what was declined may be up for offer again. */
  fun refresh() {
    refreshes.value++
  }

  /** Start on the card: a session on the suggestion, so its own steps come first. */
  fun start() {
    val item = state.value?.pick?.item ?: return
    sessions.start(item.id, method = SuggestionCard.SUGGESTED_METHOD)
  }

  /** Not now on the card: this one is passed on for the rest of today, and the next suggestion shows. */
  fun notNow() {
    val item = state.value?.pick?.item ?: return
    store.skip(ItemRefs.of(item), todo.now())
    refresh()
  }

  /** The row's Start: the most pressing thing that can be started. */
  fun rowStart() =
    scope.launch {
      val item = SuggestionCard.rowStart(open()) ?: return@launch nothing()
      sessions.start(item.id, method = SuggestionCard.MENU_METHOD)
    }

  /** I have 15 minutes and Low energy: one thing picked for the stretch, started, and why it was picked. */
  fun energy(level: EnergyLevel) =
    scope.launch {
      val now = todo.now()
      val pick = EnergyPicks.pick(open(), level, now.date, store.declined(now)) ?: return@launch nothing()
      tell(EnergyPicks.reply(level, pick))
      sessions.start(pick.item.id, method = SuggestionCard.ENERGY_METHOD)
    }

  /** What the buttons can pick: everything open but what's waiting on someone. */
  private suspend fun open(): List<SuggestItem> {
    val quiet = around.quiet(todo.now().date)
    return todo.observe().first().filter { !it.done && !it.canceled && it.id !in quiet }.map { it.toSuggestItem() }
  }

  /** The same "nothing to pick" twice in a row says nothing new, so the second press stays quiet. */
  private fun nothing() {
    if (lastSaid != Activation.NOTHING_TO_PICK) tell(Activation.NOTHING_TO_PICK)
  }

  private fun tell(text: String) {
    lastSaid = text
    say(text)
  }

  private companion object {
    /** How long it keeps working things out after the page stops watching, so a turn of the phone doesn't start over. */
    const val STAYS_MILLIS = 5_000L
  }
}
