package io.github.dl4p1n.waypoint.ui.week

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.week.WeekLayout
import io.github.dl4p1n.waypoint.week.WeekSources
import io.github.dl4p1n.waypoint.week.WeekView
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.data.of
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
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinTimeZone

/**
 * The Week page: one Sunday-to-Saturday week of the regular schedule, calendar events and To do's dated items, with
 * Previous week, This week and Next week. The clock is passed in, and the page moves on each minute. The week itself
 * is worked out by the shared WeekSources and WeekLayout (week/ in the shared module), on kotlinx-datetime.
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
  private val start = MutableStateFlow(WeekLayout.startOf(now().toLocalDate().toKotlinLocalDate()))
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
          combine(schedule.observeEntries(), schedule.observeCalendars(), schedule.observeOccurrences(week.toJavaLocalDate().minusDays(Commitments.LOOK_DAYS + 1L), week.toJavaLocalDate().plusDays(Commitments.LOOK_DAYS + 7L))) { entries, calendars, occurrences ->
            Triple(entries, calendars, occurrences)
          }
        combine(items, parts, clock, filters, picked) { list, (entries, calendars, occurrences), time, filterList, pickedId ->
          val commitments = schedule.commitments(entries.map { it.second.copy(id = it.first.toString()) }, calendars.map { it.info }, occurrences)
          val filter = filterList.firstOrNull { it.id == pickedId }
          WeekSources.build(week, list.map { ItemEntity.of(it) }, commitments, occurrences, time.toKotlinLocalDateTime(), zone().toKotlinTimeZone(), filter = filter, filters = filterList)
        }
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  /** Picks a filter, or All with null, as To do's column does: the same one is open on To do next time. */
  fun pickFilter(filter: TodoFilter?) {
    prefs?.filterId = filter?.id
    picked.value = filter?.id
  }

  fun previous() = start.value.let { start.value = it.minus(1, DateTimeUnit.WEEK) }

  fun next() = start.value.let { start.value = it.plus(1, DateTimeUnit.WEEK) }

  fun thisWeek() {
    start.value = WeekLayout.startOf(now().toLocalDate().toKotlinLocalDate())
  }

  fun weekOf(date: LocalDate) {
    start.value = WeekLayout.startOf(date.toKotlinLocalDate())
  }

  /** Done, or open again, for a calendar deadline, exam, appointment or event. */
  fun setDone(occurrence: StoredOccurrence, done: Boolean) {
    viewModelScope.launch { schedule.setDone(occurrence, done) }
  }
}
