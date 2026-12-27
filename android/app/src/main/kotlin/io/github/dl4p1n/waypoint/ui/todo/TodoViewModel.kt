package io.github.dl4p1n.waypoint.ui.todo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.core.CaptureResult
import io.github.dl4p1n.waypoint.core.Feedback
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.calendar.ScheduleReply
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.extras.FeedbackRepository
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroup
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.core.ListCaptureRules
import io.github.dl4p1n.waypoint.core.WantRules
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.QuickCapture
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.todo.Reschedule
import io.github.dl4p1n.waypoint.core.asksForTime
import io.github.dl4p1n.waypoint.core.moved
import io.github.dl4p1n.waypoint.core.movedSeveral
import io.github.dl4p1n.waypoint.todo.RowActions
import io.github.dl4p1n.waypoint.todo.RowSelection
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.core.SetupLine
import io.github.dl4p1n.waypoint.filters.StandIn
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.core.matches
import io.github.dl4p1n.waypoint.core.matchesSearch
import io.github.dl4p1n.waypoint.core.counts
import io.github.dl4p1n.waypoint.core.canMove
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.data.DeletedItem
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.Snapshot
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.datetime.toKotlinLocalDate
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The choices To do remembers between visits. */
interface ListPrefs {
  var hideDone: Boolean

  /** The filter picked last, or null for All. */
  var filterId: Long?
    get() = null
    set(_) {}

  /** The setup card: null until the first visit decides, then SetupCard.SHOWING or SetupCard.DONE. */
  var setupCard: String?
    get() = SetupCard.DONE
    set(_) {}
}

/** One of To do's filters, with its words: "Personal  ·  10". Null [filter] is All. */
data class FilterChoice(val filter: TodoFilter?, val label: String)

/** Doses, Waiting on and This didn't help, for the rows and their menu. Left out where they aren't wanted, such as a test of the rows. */
class TodoExtras(val doses: DoseRepository, val waiting: WaitingStore, val feedback: FeedbackRepository)

data class TodoUiState(
  val groups: List<ItemGroup> = emptyList(),
  val doneCount: Int = 0,
  val hideDone: Boolean = false,
  val loaded: Boolean = false,
  val today: LocalDate = LocalDate.MIN,
  val filters: List<FilterChoice> = emptyList(),
  /** Every filter there is, Personal first, for the menu's Move to filter. */
  val allFilters: List<TodoFilter> = emptyList(),
  val filter: TodoFilter? = null,
  val search: String = "",
  val selection: RowSelection = RowSelection.None,
  /** Rows whose full text was opened from the menu. */
  val expanded: Set<Long> = emptySet(),
  val setupLines: List<SetupLine> = emptyList(),
  /** What the bar at the top says, with Undo when there's a way back. */
  val bar: UiMessage? = null,
  /** Every open item that's waiting on someone, by id. */
  val waiting: Map<Long, Waiting> = emptyMap(),
  /** Whether the Waiting on entry is picked, which shows only waits. */
  val waitingOnly: Boolean = false,
  /** Whether Waiting on has a place among the filters. */
  val offersWaiting: Boolean = false,
  /** Whether the quiet line "Nothing from your calendars in the next 7 days." shows. */
  val quietWeek: Boolean = false,
) {
  val isEmpty: Boolean get() = loaded && groups.isEmpty()

  /** "To do", the filter's name while one is picked, or Waiting on. */
  val title: String get() = if (waitingOnly) WaitingOn.FILTER else filter?.name ?: TodoPageWords.PAGE_TITLE

  /** "Waiting on  ·  2". */
  val waitingLabel: String get() = WaitingOn.filterLabel(waiting.size)

  /** A row's line under its title, with its wait after the rest: "Waiting on Prof. Quill until Thu, Nov 12". */
  fun detail(item: Item): String = listOfNotNull(ItemGroups.rowDetail(item).ifEmpty { null }, WaitingOn.detail(waiting[item.id])).joinToString("  ·  ")

  val emptyText: String get() = TodoPageWords.empty(search, filter, setupLines.any { it.key == SetupCard.FIRST_TASK })

  /** Every row on screen, steps included, in the order they're shown. */
  val shown: List<Item> by lazy { groups.flatMap { group -> group.rows.flatMap { listOf(it.item) + it.shownSteps } } }

  /** The selected rows, in the order they're shown. */
  val selectedItems: List<Item> get() = shown.filter { it.id in selection }

  /** Whether a row's full text shows under it: while it's selected, or opened from the menu. */
  fun showsFullText(item: Item): Boolean = !item.body.isNullOrBlank() && (item.id in selection || item.id in expanded)

  /** Whether Move to filter has anywhere to go. */
  fun canMove(item: Item): Boolean = TodoFilters.canMove(item, allFilters)
}

/** A line for the bar, with Undo when the change can be taken back. */
class UiMessage(val text: String, val undo: (suspend () -> Unit)? = null) {
  val id: Long = ids.incrementAndGet()

  /** A second action on the bar, such as a correction's "Also for 2 like it". */
  var also: UiAlso? = null
    private set

  fun withAlso(also: UiAlso?) = apply { this.also = also }

  /** Runs once a page has taken this message for its bar ([MessageBus.take]), for one that must not be lost unseen. */
  var taken: (() -> Unit)? = null
    private set

  fun whenTaken(run: () -> Unit) = apply { taken = run }

  private companion object {
    val ids = AtomicLong()
  }
}

/** A second action on the bar, such as a correction's "Also for 2 like it", which says what it did in a message of its own. */
class UiAlso(val label: String, val run: suspend () -> UiMessage?)

/** A schedule reply as the bar shows it. */
fun ScheduleReply.toUi(): UiMessage = UiMessage(text, undo).withAlso(also?.let { a -> UiAlso(a.label) { a.run().takeIf { it.ok }?.toUi() } })

/**
 * What To do and Week do with calendar events (docs/design/general-calendar-plan.md 2.5 and 3.4): the typed items that
 * stand in for one, What is this? and Hide this series, and Not the same.
 */
class CalendarHooks(
  val matchedItems: Flow<Set<Long>>,
  val correct: suspend (occurrenceId: Long, type: EventType?) -> ScheduleReply,
  val notTheSame: suspend (itemId: Long, title: String) -> ScheduleReply?,
  /** Remind me before for the occurrence's whole series: minutes, the evening before (-1), or none (null). */
  val remindBefore: suspend (occurrenceId: Long, minutes: Int?) -> ScheduleReply? = { _, _ -> null },
  /** The series' own Remind me before, so the menu offers No reminder only when there is one. */
  val seriesRemindBefore: suspend (occurrenceId: Long) -> Int? = { null },
  /** Each typed item that stands in for a calendar event, by item id, so it shows under that calendar (plan 2.4). */
  val standIns: Flow<Map<Long, StandIn>> = flowOf(emptyMap()),
  /** Whether the calendars have nothing from a day to six days on, for To do's quiet line. */
  val quietWeek: (today: LocalDate) -> Flow<Boolean> = { flowOf(false) },
)

/** The typed items, the calendar rows and their waits, with what To do knows of the calendars. */
private data class Listed(val items: List<Item>, val waits: Map<Long, Waiting>, val standIns: Map<Long, StandIn>, val quietWeek: Boolean)

/**
 * Messages from outside To do and Week's own rows, such as after saving on the edit screen, a suggestion or a sync.
 * The newest waits here until a page showing a bar takes it, and only one page ever does: To do and Week both stay
 * alive in the pager, so a message handed to both would show twice, or later on the page the user wasn't on.
 */
class MessageBus {
  private val waiting = MutableStateFlow<UiMessage?>(null)

  /** The message waiting, each time a new one is said. It stays until [take]n, and a newer one replaces it. */
  val messages: Flow<UiMessage> = waiting.filterNotNull()

  fun say(message: UiMessage) {
    waiting.value = message
  }

  /** Takes [message] for one page's bar. False when another page took it first, or a newer one replaced it. */
  fun take(message: UiMessage): Boolean = waiting.compareAndSet(message, null).also { if (it) message.taken?.invoke() }
}

/** What only this screen knows: what's picked, typed and open. */
private data class LocalState(
  val filterId: Long? = null,
  val waitingOnly: Boolean = false,
  val search: String = "",
  val selection: RowSelection = RowSelection.None,
  val expanded: Set<Long> = emptySet(),
  val setup: String? = null,
  val bar: UiMessage? = null,
)

/**
 * To do. [filterStore] is null where filters aren't wanted, such as a test of the rows on their own. Every change says
 * what it did on the bar at the top, with one Undo, and the bar stays until the next change or its ✕, as on the PC.
 */
class TodoViewModel(
  private val repository: TodoRepository,
  private val prefs: ListPrefs,
  private val bus: MessageBus = MessageBus(),
  private val filterStore: FilterRepository? = null,
  private val lists: ListsRepository? = null,
  /**
   * Calendar events shown as rows (CalendarTodo), with negative ids so they're never taken for typed items, and what
   * their box does. Their menu is the page's own; they can't be picked with others.
   */
  private val calendarRows: Flow<List<Item>> = flowOf(emptyList()),
  private val calendarDone: suspend (occurrenceId: Long, done: Boolean) -> Unit = { _, _ -> },
  private val extras: TodoExtras? = null,
  private val calendar: CalendarHooks? = null,
  private val budget: BudgetStore? = null,
) : ViewModel() {
  /** Typed items that show for a calendar event too, whose menu has Not the same. */
  val matchedItems: StateFlow<Set<Long>> = calendar?.matchedItems?.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet()) ?: MutableStateFlow(emptySet())

  /** The user's lists' names, so "add sunscreen to packing" can go on Packing. */
  private val listNames: StateFlow<List<String>>? = lists?.observeNames()?.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val hideDone = MutableStateFlow(prefs.hideDone)
  private val local = MutableStateFlow(LocalState(filterId = prefs.filterId))

  /** Today, checked each minute so the groups move on at midnight. */
  private val today: Flow<LocalDate> =
    flow {
        while (true) {
          emit(repository.now().toLocalDate())
          delay(60_000)
        }
      }
      .distinctUntilChanged()

  private val filterList: Flow<List<TodoFilter>> = filterStore?.observe() ?: flowOf(emptyList())

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val listAndWaits: Flow<Listed> =
    combine(
      repository.observeList().combine(calendarRows) { typed, calendar -> typed + calendar },
      extras?.waiting?.observe() ?: flowOf(emptyMap()),
      calendar?.standIns ?: flowOf(emptyMap()),
      calendar?.let { hooks -> today.flatMapLatest { hooks.quietWeek(it) } } ?: flowOf(false),
    ) { items, waits, standIns, quiet -> Listed(items, waits, standIns, quiet) }

  val state: StateFlow<TodoUiState> =
    combine(listAndWaits, filterList, hideDone, today, local) { listed, filters, hide, today, local -> build(listed, filters, hide, today, local) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodoUiState())

  init {
    // A dose whose day ended unanswered moves on, as the PC does whenever it looks.
    extras?.let { viewModelScope.launch { runCatching { it.doses.catchUp() } } }
    viewModelScope.launch {
      filterStore?.ensurePersonal()
      val decided = SetupCard.decide(prefs.setupCard, repository.observeList().first().isNotEmpty())
      prefs.setupCard = decided
      local.update { it.copy(setup = decided) }
    }
  }

  private fun build(listed: Listed, filters: List<TodoFilter>, hide: Boolean, today: LocalDate, local: LocalState): TodoUiState {
    val (items, waits, standIns) = listed
    val waitingOnly = local.waitingOnly && extras != null
    val filter = if (waitingOnly) null else filters.firstOrNull { it.id == local.filterId }
    val shown = ItemGroups.visible(items, today, hide)
    val stepsOf = shown.filter { it.parentItemId != null }.groupBy { it.parentItemId }
    // The Waiting on entry shows only waits. Anywhere else, one that isn't due yet is left out, unless a search is
    // typed, so it can always be found.
    fun passesWaiting(item: Item): Boolean {
      val wait = waits[item.id]
      return if (waitingOnly) wait != null else wait == null || wait.isDue(today.toKotlinLocalDate()) || local.search.isNotBlank()
    }
    fun passes(item: Item) =
      TodoFilters.matches(filter, item, filters, standIns) && passesWaiting(item) && TodoFilters.matchesSearch(local.search, item, stepsOf[item.id].orEmpty())
    val tops = shown.filter { it.parentItemId == null && passes(it) }
    val topIds = tops.map { it.id }.toSet()
    val groups = ItemGroups.byDay(tops + shown.filter { it.parentItemId in topIds }, today)
    val doneCount = items.count { it.parentItemId == null && ItemGroups.showsWhenDone(it, today) && passes(it) }
    val counts = TodoFilters.counts(filters, items, standIns)
    val choices = listOf(FilterChoice(null, TodoFilters.ALL)) + filters.map { FilterChoice(it, TodoFilters.label(it, counts[it.id] ?: 0)) }
    val shownIds = groups.flatMap { group -> group.rows.flatMap { row -> listOf(row.item.id) + row.shownSteps.map { it.id } } }.toSet()
    val lines = SetupCard.lines(local.setup, items.isNotEmpty())
    // Once every line is done, the card is gone for good.
    if (local.setup == SetupCard.SHOWING && lines.isEmpty() && prefs.setupCard != SetupCard.DONE) prefs.setupCard = SetupCard.DONE
    return TodoUiState(
      groups = groups,
      doneCount = doneCount,
      hideDone = hide,
      loaded = true,
      today = today,
      filters = choices,
      allFilters = filters,
      filter = filter,
      search = local.search,
      selection = local.selection.keep(shownIds),
      expanded = local.expanded intersect shownIds,
      setupLines = lines,
      bar = local.bar,
      waiting = waits,
      waitingOnly = waitingOnly,
      offersWaiting = extras != null,
      quietWeek = listed.quietWeek,
    )
  }

  fun today(): LocalDate = repository.now().toLocalDate()

  /** Shows a line on this page's bar, replacing what was there. */
  fun say(message: UiMessage) = local.update { it.copy(bar = message) }

  /**
   * Shows the app's messages ([MessageBus]) on this page's bar, for as long as it runs: the page runs it only while
   * it's the one showing, so a message lands on the page the user is looking at, and on no other.
   */
  suspend fun showMessagesFromElsewhere() {
    bus.messages.collect { message -> if (bus.take(message)) say(message) }
  }

  fun setHideDone(hide: Boolean) {
    prefs.hideDone = hide
    hideDone.value = hide
  }

  // The bar.

  /** The bar's Undo: puts the change back, and the bar goes. */
  fun undo(message: UiMessage) {
    val undo = message.undo
    local.update { if (it.bar?.id == message.id) it.copy(bar = null) else it }
    if (undo != null) viewModelScope.launch { undo() }
  }

  /** The bar's second action: the bar goes, and what it did shows in its place. */
  fun runAlso(message: UiMessage) {
    val also = message.also ?: return
    local.update { if (it.bar?.id == message.id) it.copy(bar = null) else it }
    viewModelScope.launch { also.run()?.let(::say) }
  }

  // Calendar events.

  /** What is this?: the whole series is [type] from now on, or hidden when [type] is null. */
  fun correct(occurrenceId: Long, type: EventType?) =
    viewModelScope.launch { calendar?.correct?.invoke(occurrenceId, type)?.takeIf { it.ok }?.let { say(it.toUi()) } }

  /** Remind me before: one reminder for every occurrence of the series, in place of its type's own. */
  fun remindBefore(occurrenceId: Long, minutes: Int?) =
    viewModelScope.launch { calendar?.remindBefore?.invoke(occurrenceId, minutes)?.takeIf { it.ok }?.let { say(it.toUi()) } }

  /** The series' own Remind me before, or null. */
  suspend fun seriesRemindBefore(occurrenceId: Long): Int? = calendar?.seriesRemindBefore?.invoke(occurrenceId)

  /** Not the same: the typed item and the calendar event it matched show on their own, for good. */
  fun notTheSame(item: Item) = viewModelScope.launch { calendar?.notTheSame?.invoke(item.id, item.title)?.let { say(it.toUi()) } }

  /** The bar's ✕. */
  fun closeBar() = local.update { it.copy(bar = null) }

  /** Looking around, such as picking a filter: a plain message goes, and a way back stays, since nothing changed. */
  private fun lookedAround() = local.update { if (it.bar?.undo == null) it.copy(bar = null) else it }

  // Filters and search.

  fun pickFilter(filter: TodoFilter?) {
    prefs.filterId = filter?.id
    local.update { it.copy(filterId = filter?.id, waitingOnly = false, selection = RowSelection.None) }
    lookedAround()
  }

  /** Takes up the filter picked on Week, which remembers its pick in the same place, when To do is shown again. */
  fun takeUpRememberedFilter() {
    val remembered = prefs.filterId
    if (remembered != local.value.filterId) local.update { it.copy(filterId = remembered, waitingOnly = false, selection = RowSelection.None) }
  }

  /** The Waiting on entry: only the items waiting on someone, due or not. */
  fun pickWaiting() {
    local.update { it.copy(waitingOnly = true, selection = RowSelection.None) }
    lookedAround()
  }

  fun setSearch(text: String) = local.update { it.copy(search = text) }

  /** What's wrong with a new filter's name, said as it's typed, or null. */
  fun filterProblem(name: String): String? = TodoFilters.problem(name, state.value.allFilters)

  /** Makes a filter of the user's own and opens it. Returns what's wrong with the name, or null once it's made. */
  suspend fun createFilter(name: String): String? {
    val store = filterStore ?: return null
    val made = store.create(name)
    made.filter?.let {
      pickFilter(it)
      // Something changed, so an older message's Undo may no longer hold.
      closeBar()
    }
    return made.problem
  }

  fun removeFilter(filter: TodoFilter) {
    val store = filterStore ?: return
    viewModelScope.launch {
      if (!store.remove(filter.id)) return@launch
      if (local.value.filterId == filter.id) pickFilter(null)
      val personal = state.value.allFilters.firstOrNull { it.source == FilterSource.Personal }?.name ?: TodoFilters.PERSONAL
      say(UiMessage(TodoFilters.removed(filter, personal)) { store.restore(filter.id) })
    }
  }

  /** Files a row under another filter, or back under Personal. */
  fun moveToFilter(item: Item, filter: TodoFilter) {
    val store = filterStore ?: return
    viewModelScope.launch {
      if (store.file(item, filter.id.takeIf { filter.source == FilterSource.Custom })) say(UiMessage(TodoFilters.moved(item.title, filter)))
    }
  }

  // Picking rows.

  /** A tap on a row's words. */
  fun tapRow(item: Item) {
    if (CalendarTodo.isCalendarRow(item)) return
    local.update { it.copy(selection = state.value.selection.tap(item.id)) }
  }

  /** A long press on a row. */
  fun longPressRow(item: Item) {
    if (CalendarTodo.isCalendarRow(item)) return
    local.update { it.copy(selection = state.value.selection.longPress(item.id)) }
  }

  fun clearSelection() = local.update { it.copy(selection = RowSelection.None) }

  /** Show full text and Hide full text, from the menu. */
  fun toggleFullText(item: Item) =
    local.update { it.copy(expanded = if (item.id in it.expanded) it.expanded - item.id else it.expanded + item.id) }

  // One row.

  /**
   * The box: an open item is done, and a done one is open again. Both can be undone from the bar. A dose's box is its
   * Took it, kept once for its day, with no Undo, as on the PC.
   */
  fun toggleDone(item: Item) {
    when {
      CalendarTodo.isCalendarRow(item) -> setCalendarDone(item, !item.done)
      item.done -> reopen(item)
      Doses.isDose(item) && extras != null -> tookIt(item)
      else -> finish(item)
    }
  }

  // Doses.

  /** A dose's Took it. It's kept once for its day, so a second one says when it was already marked. It has no Undo. */
  fun tookIt(item: Item) =
    viewModelScope.launch {
      val doses = extras?.doses ?: return@launch
      val reply = doses.take(item.id)
      if (reply != null) say(UiMessage(reply.text)) else finish(item)
    }

  /** Mark as a dose, or Not a dose. */
  fun setDose(item: Item, dose: Boolean) =
    viewModelScope.launch { extras?.doses?.let { say(UiMessage(it.setDose(item.id, dose))) } }

  // Waiting on.

  /** Waiting on someone... saved. Returns what's wrong, or null once it's saved. */
  suspend fun markWaiting(item: Item, who: String, followUp: LocalDate, email: String?): String? {
    val waiting = extras?.waiting ?: return null
    val problem = waiting.mark(item.id, who, followUp.toKotlinLocalDate(), email)
    if (problem == null) say(UiMessage("Waiting on ${who.trim()}"))
    return problem
  }

  fun stillWaiting(item: Item, until: LocalDate?) =
    viewModelScope.launch { extras?.waiting?.let { say(UiMessage(it.stillWaiting(item.id, until?.toKotlinLocalDate()))) } }

  fun stopWaiting(item: Item) =
    viewModelScope.launch { extras?.waiting?.stop(item.id)?.let { say(UiMessage(WaitingOn.stopped(it.who))) } }

  // This didn't help.

  /** Keeps a This didn't help from the row menu, and returns its id, for the optional line. */
  suspend fun didntHelp(item: Item): Long? = extras?.feedback?.add(Feedback.ROW, item.id)

  fun noteFeedback(id: Long, note: String?) {
    if (note.isNullOrBlank()) return
    viewModelScope.launch { extras?.feedback?.note(id, note) }
  }

  /** Done, or open again, for a calendar event's row, with Undo on the bar. */
  fun setCalendarDone(item: Item, done: Boolean) =
    viewModelScope.launch {
      val id = CalendarTodo.occurrenceId(item)
      calendarDone(id, done)
      say(UiMessage(if (done) Messages.markedDone(item.title) else Messages.reopened(item.title)) { calendarDone(id, !done) })
    }

  fun finish(item: Item) =
    viewModelScope.launch {
      if (repository.finish(item.id) != null) {
        say(UiMessage(Messages.markedDone(item.title)) { repository.reopen(item.id) })
      }
    }

  fun reopen(item: Item) =
    viewModelScope.launch {
      if (repository.reopen(item.id)) {
        say(UiMessage(Messages.reopened(item.title)) { repository.finish(item.id) })
      }
    }

  /** Moves a row to a new day, and to [time] when one was picked. Undo puts it back as it was. */
  fun reschedule(item: Item, date: LocalDate, time: LocalTime? = null) =
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      val moved =
        if (time == null || !Reschedule.asksForTime(before.item)) {
          repository.reschedule(item.id, date) ?: return@launch
        } else {
          repository.update(Reschedule.moved(before.item, date, time))
        }
      say(UiMessage(Messages.moved(moved.title, date, moved.dueTime)) { repository.restore(before) })
    }

  fun rename(item: Item, title: String) {
    if (title.isBlank() || title.trim() == item.title) return
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      val renamed = repository.rename(item.id, title) ?: return@launch
      say(UiMessage(Messages.renamed(renamed.title)) { repository.restore(before) })
    }
  }

  fun stopReminders(item: Item) =
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      repository.stopReminders(item.id) ?: return@launch
      say(UiMessage(Messages.noMoreReminders(item.title)) { repository.restore(before) })
    }

  fun delete(item: Item) =
    viewModelScope.launch {
      val deleted = repository.delete(item.id) ?: return@launch
      say(UiMessage(Messages.deleted(item.title)) { repository.undoDelete(deleted) })
    }

  // Several rows, each through the same path as its own menu, with one Undo for all of them.

  /** A dose among them is its Took it, kept as taken with no Undo, so Undo puts back only the others. */
  fun finishSeveral() {
    val items = state.value.selectedItems.filter { !it.done }
    clearSelection()
    viewModelScope.launch {
      val (doses, others) = items.partition { Doses.isDose(it) && extras != null }
      val replies = doses.mapNotNull { extras?.doses?.take(it.id) }
      val finished = others.filter { repository.finish(it.id) != null }
      val count = finished.size + replies.count { it.recorded }
      when {
        count == 0 -> replies.lastOrNull()?.let { say(UiMessage(it.text)) }
        finished.isEmpty() -> say(UiMessage(RowActions.markedSeveral(count)))
        else -> say(UiMessage(RowActions.markedSeveral(count)) { finished.forEach { repository.reopen(it.id) } })
      }
    }
  }

  fun deleteSeveral() {
    val items = state.value.selectedItems
    clearSelection()
    viewModelScope.launch {
      val deleted: List<DeletedItem> = items.mapNotNull { repository.delete(it.id) }
      if (deleted.isEmpty()) return@launch
      say(UiMessage(RowActions.deletedSeveral(deleted.size)) { deleted.forEach { repository.undoDelete(it) } })
    }
  }

  /** Moves every selected row to [date], each keeping its own time. */
  fun rescheduleSeveral(date: LocalDate) {
    val items = state.value.selectedItems.filter { !it.done }
    clearSelection()
    viewModelScope.launch {
      val before: List<Snapshot> = items.mapNotNull { repository.snapshot(it.id) }
      val moved = before.filter { repository.reschedule(it.item.id, date) != null }
      if (moved.isEmpty()) return@launch
      say(UiMessage(RowActions.movedSeveral(moved.size, date)) { moved.forEach { repository.restore(it) } })
    }
  }

  // The setup card.

  fun hideSetup() {
    prefs.setupCard = SetupCard.DONE
    local.update { it.copy(setup = SetupCard.DONE) }
  }

  /**
   * Quick capture: reads the line on the phone and adds what it makes, saying so in the PC's words. Returns false
   * when the line can't be used yet, so it stays in the box with a hint. Something added while one of the user's own
   * filters is open is filed there, so it lands where it's being looked for.
   */
  fun capture(text: String): Boolean {
    // "Did I take my meds?" is answered from the taken times kept, with no sorter, so it only ever says what was
    // marked. One that names nothing marked as a dose is read like anything else typed. "still waiting" and "draft
    // follow up" answer the last follow-up nudge.
    val extras = extras
    if (extras != null && (Doses.parseQuestion(text) != null || WaitingOn.parseWord(text) != null)) {
      viewModelScope.launch {
        val answer = extras.doses.reply(text) ?: extras.waiting.applyWord(text)
        if (answer != null) say(UiMessage(answer)) else captureLine(text)
      }
      return true
    }
    return captureLine(text)
  }

  private fun captureLine(text: String): Boolean {
    if (lists != null) {
      // "buy milk" and "add milk to shopping" go on the list, as the PC's sorter sends them.
      ListCaptureRules.read(text, listNames?.value.orEmpty(), repository.now().toKotlinLocalDateTime())?.let { toList ->
        viewModelScope.launch {
          val added = lists.addFromCapture(toList)
          say(UiMessage(added.message, if (added.changed) ({ lists.undoAdd(added) }) else null))
        }
        return true
      }
    }
    // "I want headphones for $80" goes on the wait list, as on the PC.
    if (budget != null) {
      WantRules.read(text)?.let { want ->
        viewModelScope.launch {
          val parked = budget.park(want)
          say(UiMessage(parked.message) { say(UiMessage(budget.unpark(parked.id))) })
        }
        return true
      }
    }
    // "dentist friday 3pm and gym saturday at 9am" is two things, each added with its own day and time, as on the PC.
    QuickCapture.parseApart(text, repository.now())?.let { several ->
      val filed = state.value.filter?.takeIf { it.source == FilterSource.Custom }?.id
      viewModelScope.launch {
        val added = several.map { repository.add(it.toItem().copy(filterId = filed)) }
        say(UiMessage(several.joinToString(". ") { it.confirmation }) { added.forEach { repository.delete(it.id) } })
      }
      return true
    }
    return when (val result = QuickCapture.parseWhole(text, repository.now())) {
      CaptureResult.Empty -> false
      is CaptureResult.Hint -> {
        say(UiMessage(result.message))
        false
      }
      is CaptureResult.Added -> {
        val filed = state.value.filter?.takeIf { it.source == FilterSource.Custom }?.id
        viewModelScope.launch {
          val added = repository.add(result.capture.toItem().copy(filterId = filed))
          say(UiMessage(listOfNotNull(result.capture.confirmation, result.more).joinToString(". ")) { repository.delete(added.id) })
        }
        true
      }
    }
  }
}
