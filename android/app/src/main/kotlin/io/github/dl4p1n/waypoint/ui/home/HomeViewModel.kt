package io.github.dl4p1n.waypoint.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Doses
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.core.budget.BudgetBook
import io.github.dl4p1n.waypoint.core.budget.BudgetData
import io.github.dl4p1n.waypoint.core.budget.BudgetLinks
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.core.home.HomeSummary
import io.github.dl4p1n.waypoint.core.home.NightAhead
import io.github.dl4p1n.waypoint.core.home.PaymentToSort
import io.github.dl4p1n.waypoint.data.NoteRowData
import io.github.dl4p1n.waypoint.data.evening.nightAhead
import io.github.dl4p1n.waypoint.ui.notes.NotesData
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Budget as Home and the bottom bar glance at it. */
data class MoneyGlance(val safeToSpend: Long? = null, val safeReason: String? = null, val leftThisWeek: Long? = null, val payments: List<PaymentToSort> = emptyList()) {
  companion object {
    fun of(data: BudgetData, today: LocalDate, zone: ZoneId): MoneyGlance {
      val book = BudgetBook(data, zone, null)
      return MoneyGlance(
        safeToSpend = book.safeToSpend(today)?.takeIf { it > 0 },
        safeReason = book.safeToSpendReason(today),
        leftThisWeek = BudgetLinks.leftThisWeek(data, today, zone),
        payments = book.waitingRepayments().map { PaymentToSort(it.leftCents, it.payer) },
      )
    }
  }
}

/**
 * Where Home and More read from: the app's own repositories, each a flow, so both follow every change. One per app;
 * the flows are cold, so nothing is read until a screen collects them.
 */
class HomeSources(private val app: WaypointApp) {
  fun now(): LocalDateTime = app.repository.now()

  /** The clock, once a minute, for the greeting and what's next. */
  val clock: Flow<LocalDateTime> = flow {
    while (true) {
      emit(now())
      delay(30_000)
    }
  }

  /** To do's rows: typed items and the calendar's, as To do lists them. */
  val items: Flow<List<Item>> = run {
    val calendar = CalendarTodo.rowsByDay(clock.map { it.toLocalDate() }, app.schedule::observeOccurrences, ZoneId.systemDefault())
    app.repository.observeList().combine(calendar) { typed, events -> typed + events }
  }

  val waits: Flow<Map<Long, Waiting>> = app.waiting.observe()

  val money: Flow<MoneyGlance> =
    app.budget.observe().map { MoneyGlance.of(it, app.budget.now().toLocalDate(), app.budget.zone) }.flowOn(Dispatchers.Default)

  val lists: Flow<List<ListOverview>> = app.lists.observeOverview()

  val notes: Flow<List<NoteRowData>> = NotesData.repository(app).observeRows()

  /** Tonight's plan, read again each minute, as bedtime follows the calendar and work hours. */
  val night: Flow<NightAhead?> = flow {
    while (true) {
      emit(runCatching { app.evening.nightAhead() }.getOrNull())
      delay(60_000)
    }
  }
}

/** Everything Home shows. [loaded] is false until the first read, so nothing flashes "nothing left". */
data class HomeUi(
  val loaded: Boolean = false,
  val now: LocalDateTime = LocalDateTime.MIN,
  val leftToday: Int = 0,
  val overdue: Int = 0,
  val upNext: List<Item> = emptyList(),
  val nextTimed: Item? = null,
  val money: MoneyGlance = MoneyGlance(),
  val night: NightAhead? = null,
  val shopping: ListOverview? = null,
  val waiting: Waiting? = null,
  val waitingCount: Int = 0,
  val latestNote: NoteRowData? = null,
  val bar: UiMessage? = null,
) {
  val today: LocalDate get() = now.toLocalDate()
  val greeting: String get() = HomeSummary.greeting(now.toLocalTime())
  val subLine: String get() = HomeSummary.subLine(leftToday, overdue, money.payments.size)
}

private data class Tasks(val items: List<Item>, val waits: Map<Long, Waiting>, val now: LocalDateTime)

private data class Keep(val lists: List<ListOverview>, val notes: List<NoteRowData>, val night: NightAhead?)

class HomeViewModel(private val app: WaypointApp, sources: HomeSources = HomeSources(app)) : ViewModel() {
  private val bar = MutableStateFlow<UiMessage?>(null)

  private val tasks = combine(sources.items, sources.waits, sources.clock.distinctUntilChanged { a, b -> a.truncatedTo(ChronoUnit.MINUTES) == b.truncatedTo(ChronoUnit.MINUTES) }) { items, waits, now ->
    Tasks(items, waits, now)
  }

  private val keep = combine(sources.lists, sources.notes, sources.night) { lists, notes, night -> Keep(lists, notes, night) }

  val state: StateFlow<HomeUi> =
    combine(tasks, sources.money, keep, bar) { tasks, money, keep, bar ->
        val today = tasks.now.toLocalDate()
        HomeUi(
          loaded = true,
          now = tasks.now,
          leftToday = HomeSummary.leftToday(tasks.items, today),
          overdue = HomeSummary.overdue(tasks.items, today),
          upNext = HomeSummary.upNext(tasks.items, today, tasks.waits),
          nextTimed = HomeSummary.nextTimed(tasks.items, tasks.now),
          money = money,
          night = keep.night,
          shopping = keep.lists.firstOrNull { it.isShopping },
          waiting = HomeSummary.firstWait(tasks.waits.values),
          waitingCount = tasks.waits.size,
          latestNote = keep.notes.maxByOrNull { it.id },
          bar = bar,
        )
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

  /** An Up next row's box: done, with Undo, as on To do. A dose is Took it; a calendar event is marked done there. */
  fun finish(item: Item) =
    viewModelScope.launch {
      when {
        CalendarTodo.isCalendarRow(item) -> {
          val id = CalendarTodo.occurrenceId(item)
          app.schedule.setDone(id, true)
          bar.value = UiMessage(Messages.markedDone(item.title)) { app.schedule.setDone(id, false) }
        }
        Doses.isDose(item) -> {
          val reply = app.doses.take(item.id)
          if (reply != null) bar.value = UiMessage(reply.text) else finishTyped(item)
        }
        else -> finishTyped(item)
      }
    }

  private suspend fun finishTyped(item: Item) {
    if (app.repository.finish(item.id) != null) bar.value = UiMessage(Messages.markedDone(item.title)) { app.repository.reopen(item.id) }
  }

  /** Something Tonight's card did, on Home's bar. */
  fun say(text: String) = bar.update { UiMessage(text) }

  fun undo(message: UiMessage) {
    bar.update { null }
    message.undo?.let { viewModelScope.launch { it() } }
  }

  fun closeBar() = bar.update { null }
}

/** What More's sheet and the bottom bar show beside their names. */
data class MoreUi(
  val waitingCount: Int = 0,
  val bedtime: String? = null,
  val listsLeft: String? = null,
  val notesCount: Int = 0,
  val paymentsToSort: Int = 0,
)

/** The shell's glance: More's counts and Budget's dot. It lives as long as the activity. */
class ShellViewModel(sources: HomeSources) : ViewModel() {
  val state: StateFlow<MoreUi> =
    combine(sources.waits, sources.night, sources.lists, sources.notes, sources.money) { waits, night, lists, notes, money ->
        MoreUi(waits.size, HomeSummary.bedtimeEnd(night), HomeSummary.listsLeft(lists), notes.size, money.payments.size)
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MoreUi())
}
