package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.suggest.EnergyLevel
import io.github.dl4p1n.waypoint.core.suggest.EnergyPicks
import io.github.dl4p1n.waypoint.core.suggest.ItemRefs
import io.github.dl4p1n.waypoint.core.suggest.SuggestionCard
import io.github.dl4p1n.waypoint.core.suggest.SuggestionShown
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.suggest.SuggestionAround
import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.CalmChange
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime

/** Test tags for the suggestion card and the buttons under it. */
object SuggestionTags {
  const val CARD = "suggestion-card"
  const val SESSION = "session-going"
  const val OPEN_SESSION = "session-open"
  const val START = "suggestion-start"
  const val NOT_NOW = "suggestion-not-now"
  const val ROW_START = "row-start"
  const val FIFTEEN = "energy-fifteen"
  const val LOW_ENERGY = "energy-low"
  const val SAVE_SPOT = "save-my-spot"
}

/** Starting a session, from the card or a button: the item and where it was started from. */
fun interface SessionStarter {
  fun start(itemId: Long, method: String)
}

/**
 * The suggestion at the top of To do and the energy buttons, ported from the PC's TodayView.Cards: one pick and why,
 * Start and Not now, then Start, I have 15 minutes, Low energy and Save my spot. Everything is worked out on the
 * phone from dates, steps and what's been learned, so it's instant and works offline. [session] is the Start session
 * that's going now, if any.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionViewModel(
  private val repository: TodoRepository,
  private val store: SuggestionStore,
  private val bus: MessageBus,
  private val session: suspend () -> Session?,
  private val tickMillis: Long = 60_000L,
  private val around: SuggestionAround? = null,
) : ViewModel() {
  private val refresh = MutableStateFlow(0)
  private val ticks = flow {
    while (true) {
      emit(Unit)
      delay(tickMillis)
    }
  }

  /** What shows: worked out again when an item changes, every minute, and after Not now or coming back to To do. */
  val shown: StateFlow<SuggestionShown?> =
    combine(repository.observeList(), ticks, refresh, around?.changes() ?: flowOf(emptySet<String>())) { items, _, _, _ -> items }
      .mapLatest { items ->
        val now = repository.now()
        SuggestionCard.shown(items, now, store.skipped(now), store.declined(now), store.habits(now), session(), others = around?.busy(now.toKotlinLocalDateTime()).orEmpty(), quiet = quiet(now), windingDown = around?.windingDown(now.toKotlinLocalDateTime()) == true)
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  /** The last thing said, so pressing a button that finds nothing twice doesn't say it twice. */
  private var lastSaid: String? = null

  /** Coming back to To do, such as from a session: what's going may have changed. */
  fun refresh() {
    refresh.value++
  }

  /** Start on the card: a session on the suggestion, so its own steps come first. */
  fun start(starter: SessionStarter) {
    val item = shown.value?.pick?.item ?: return
    starter.start(item.id, SuggestionCard.SUGGESTED_METHOD)
  }

  /** Not now on the card: this one is passed on for the rest of today, and the next suggestion shows. */
  fun notNow() {
    val item = shown.value?.pick?.item ?: return
    store.skip(ItemRefs.of(item), repository.now())
    refresh()
  }

  /** The row's Start: the most pressing thing that can be started. */
  fun rowStart(starter: SessionStarter) =
    viewModelScope.launch {
      val item = SuggestionCard.rowStart(open()) ?: return@launch nothing()
      starter.start(item.id, SuggestionCard.MENU_METHOD)
    }

  /** I have 15 minutes and Low energy: one thing picked for the stretch, started, and why it was picked. */
  fun energy(level: EnergyLevel, starter: SessionStarter) =
    viewModelScope.launch {
      val now = repository.now()
      val pick = EnergyPicks.pick(open(), level, now.toLocalDate(), store.declined(now)) ?: return@launch nothing()
      say(EnergyPicks.reply(level, pick))
      starter.start(pick.item.id, SuggestionCard.ENERGY_METHOD)
    }

  /** What the buttons can pick: everything open but what's waiting on someone. */
  private suspend fun open(): List<Item> {
    val quiet = quiet(repository.now())
    return repository.observeList().first().filter { !it.done && !it.canceled && it.id !in quiet }
  }

  private suspend fun quiet(now: LocalDateTime): Set<Long> = around?.quiet(now.toLocalDate().toKotlinLocalDate()).orEmpty()

  /** The same "nothing to pick" twice in a row says nothing new, so the second press stays quiet. */
  private fun nothing() {
    if (lastSaid != Activation.NOTHING_TO_PICK) say(Activation.NOTHING_TO_PICK)
  }

  private fun say(text: String) {
    lastSaid = text
    bus.say(UiMessage(text))
  }
}

/**
 * The suggestion card, or what's going on instead, then the row of buttons, as on the PC. While a session is going, its
 * task and what to do now are here instead, with Open ([onOpenSession]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuggestionArea(viewModel: SuggestionViewModel, starter: SessionStarter, onSaveSpot: () -> Unit, onOpenSession: () -> Unit = {}, setupCard: @Composable () -> Unit = {}) {
  val shown by viewModel.shown.collectAsStateWithLifecycle()
  val state = shown ?: return
  val colors = WaypointTheme.colors
  Column {
    AppearWith(state.session) { session ->
      TodoCard(Modifier.testTag(SuggestionTags.SESSION)) {
        Column(Modifier.padding(top = 12.dp, bottom = 8.dp, end = 8.dp)) {
          Text(session.taskTitle, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
          CalmChange(session.action) { action ->
            Text(action, style = MaterialTheme.typography.bodyLarge, color = colors.text, modifier = Modifier.padding(top = 2.dp))
          }
          Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            SecondaryButton(SuggestionCard.OPEN, onOpenSession, Modifier.testTag(SuggestionTags.OPEN_SESSION))
          }
        }
      }
    }
    // The card fades and lifts in and folds away; a new pick fades up in place of the last.
    AppearWith(state.takeIf { it.showsCard }) { card ->
      TodoCard(Modifier.testTag(SuggestionTags.CARD)) {
        CalmChange(card.pick to card.busyLine) { (pick, busyLine) ->
        Column(Modifier.padding(top = 12.dp, bottom = 8.dp, end = 8.dp)) {
          if (pick == null) {
            Text(busyLine.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
          } else {
            Text(pick.item.title, style = MaterialTheme.typography.bodyLarge, color = colors.text)
            if (pick.reason.isNotEmpty()) {
              Text(pick.reason, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(top = 2.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
              LinkButton(SuggestionCard.NOT_NOW, viewModel::notNow, Modifier.testTag(SuggestionTags.NOT_NOW))
              SecondaryButton(SuggestionCard.START, { viewModel.start(starter) }, Modifier.padding(start = 6.dp).testTag(SuggestionTags.START))
            }
          }
        }
        }
      }
    }
    setupCard()
    FlowRow(
      Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Appear(state.showsStart, fold = false) {
        SecondaryButton(SuggestionCard.START, { viewModel.rowStart(starter) }, Modifier.testTag(SuggestionTags.ROW_START), quiet = true)
      }
      SecondaryButton(EnergyPicks.FIFTEEN, { viewModel.energy(EnergyLevel.FifteenMinutes, starter) }, Modifier.testTag(SuggestionTags.FIFTEEN), quiet = true)
      SecondaryButton(EnergyPicks.LOW_ENERGY, { viewModel.energy(EnergyLevel.LowEnergy, starter) }, Modifier.testTag(SuggestionTags.LOW_ENERGY), quiet = true)
      SecondaryButton(SuggestionCard.SAVE_SPOT, onSaveSpot, Modifier.testTag(SuggestionTags.SAVE_SPOT), quiet = true)
    }
  }
}
