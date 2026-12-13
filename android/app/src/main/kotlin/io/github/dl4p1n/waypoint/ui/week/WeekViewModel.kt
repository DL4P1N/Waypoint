package io.github.dl4p1n.waypoint.ui.week

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.TodoFilter
import io.github.dl4p1n.waypoint.core.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.week.WeekLayout
import io.github.dl4p1n.waypoint.core.week.WeekSources
import io.github.dl4p1n.waypoint.core.week.WeekView
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The Week page: one Sunday-to-Saturday week of the regular schedule, calendar events and To do's dated items, with
 * Previous week, This week and Next week. The clock is passed in, and the page moves on each minute.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeekViewModel(
  items: Flow<List<Item>>,
  private val schedule: ScheduleRepository,
  private val now: () -> LocalDateTime,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
  /** To do's filters, calendars and their groups included, and where the one picked is remembered, shared with To do. */
  private val filters: Flow<List<TodoFilter>> = flowOf(emptyList()),
  private val prefs: ListPrefs? = null,
) : ViewModel() {
  private val start = MutableStateFlow(WeekLayout.startOf(now().toLocalDate()))
  private val picked = MutableStateFlow(prefs?.filterId)

  private val clock: Flow<LocalDateTime> = flow {
    while (true) {
      emit(now())
      delay(60_000)
    }
  }

  val state: StateFlow<WeekView?> =
    start
      .flatMapLatest { week ->
        val parts =
          combine(schedule.observeEntries(), schedule.observeCalendars(), schedule.observeOccurrences(week.minusDays(1), week.plusDays(7))) { entries, calendars, occurrences ->
            Triple(entries, calendars, occurrences)
          }
        combine(items, parts, clock, filters, picked) { list, (entries, calendars, occurrences), time, filterList, pickedId ->
          val commitments = schedule.commitments(entries.map { it.second.copy(id = it.first.toString()) }, calendars.map { it.info }, occurrences)
          val filter = filterList.firstOrNull { it.id == pickedId }
          WeekSources.build(week, list, commitments, occurrences, time, zone(), filter = filter, filters = filterList)
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  /** Picks a filter, or All with null, as To do's column does: the same one is open on To do next time. */
  fun pickFilter(filter: TodoFilter?) {
    prefs?.filterId = filter?.id
    picked.value = filter?.id
  }

  fun previous() = start.value.let { start.value = it.minusWeeks(1) }

  fun next() = start.value.let { start.value = it.plusWeeks(1) }

  fun thisWeek() {
    start.value = WeekLayout.startOf(now().toLocalDate())
  }

  fun weekOf(date: LocalDate) {
    start.value = WeekLayout.startOf(date)
  }

  /** Done, or open again, for a calendar deadline, exam, appointment or event. */
  fun setDone(occurrence: StoredOccurrence, done: Boolean) {
    viewModelScope.launch { schedule.setDone(occurrence, done) }
  }
}
