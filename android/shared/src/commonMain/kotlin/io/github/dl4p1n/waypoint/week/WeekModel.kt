package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.filters.TodoFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** Everything the Week page shows. [view] is null until the week has been read. */
data class WeekState(val start: LocalDate, val view: WeekView? = null) {
  val loaded: Boolean get() = view != null
}

/**
 * The Week page's screen logic with no UI in it, for any Compose screen to draw, as the Android app's WeekViewModel:
 * one Sunday-to-Saturday week of the regular schedule, calendar events and To do's dated items from [WeekStore], with
 * Previous week, This week and Next week, To do's filters, and Done on a block. The page moves on with [times], each
 * minute by default. Work runs in [scope], which the screen's owner keeps for as long as the screen lives.
 *
 * The filter picked lives only as long as the model: Android remembers it in its settings, which the shared code
 * doesn't have yet, so a phone that wants it remembered passes [pickedFilterId] and saves [pickFilter]'s choice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeekModel(
  private val store: WeekStore,
  private val scope: CoroutineScope,
  pickedFilterId: Long? = null,
  times: Flow<LocalDateTime> = everyMinute(store::now),
) {
  private val start = MutableStateFlow(WeekLayout.startOf(store.now().date))
  private val picked = MutableStateFlow(pickedFilterId)

  // The week that was this week when the clock was last looked at.
  private var currentWeek = start.value

  val state: StateFlow<WeekState> =
    start
      .flatMapLatest { week -> store.observeWeek(week, picked, times).map { WeekState(week, it) } }
      .stateIn(scope, SharingStarted.Eagerly, WeekState(start.value))

  /** Picks a filter, or All with null, as To do's column does. */
  fun pickFilter(filter: TodoFilter?) {
    picked.value = filter?.id
  }

  fun previous() {
    start.value = start.value.minus(1, DateTimeUnit.WEEK)
  }

  fun next() {
    start.value = start.value.plus(1, DateTimeUnit.WEEK)
  }

  fun thisWeek() {
    currentWeek = WeekLayout.startOf(store.now().date)
    start.value = currentWeek
  }

  /**
   * Looks at the phone's date now. A page left on this week moves on to the new one once the week has turned, such
   * as after a Saturday night in the back; a week someone went to stays on show.
   */
  fun checkDay() {
    val now = WeekLayout.startOf(store.now().date)
    if (now != currentWeek && start.value == currentWeek) start.value = now
    currentWeek = now
  }

  /** The week [date] is in, for a date picked to jump to. */
  fun weekOf(date: LocalDate) {
    start.value = WeekLayout.startOf(date)
  }

  /** The box on a block: Done for an open one, open again for a done one. A regular entry has none. */
  fun toggleDone(entry: WeekEntry): Job? = toggle(entry.item?.id, entry.occurrence?.id, entry.done)

  fun toggleDone(entry: StripEntry): Job? = toggle(entry.item?.id, entry.occurrence?.id, entry.done)

  private fun toggle(itemId: Long?, occurrenceId: Long?, done: Boolean): Job? =
    when {
      occurrenceId != null -> scope.launch { store.setDone(occurrenceId, !done) }
      itemId != null -> scope.launch { store.setItemDone(itemId, !done) }
      else -> null
    }

  companion object {
    /** [now] straight away, then again each minute. */
    fun everyMinute(now: () -> LocalDateTime): Flow<LocalDateTime> = flow {
      while (true) {
        emit(now())
        delay(60_000)
      }
    }
  }
}
