package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.calendar.AlsoLikeIt
import io.github.dl4p1n.waypoint.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.CorrectionReply
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListCaptureRules
import io.github.dl4p1n.waypoint.core.WantRules
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.capture.Capture
import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.filters.FiledRow
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.FilterStore
import io.github.dl4p1n.waypoint.filters.StandIn
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/**
 * The bar at the top of To do after a change: what happened, and Undo when it can be taken back. [also] is a second
 * action, a correction's "Also for 2 like it".
 */
data class TodoBar(val text: String, val undo: (suspend () -> Unit)? = null, val also: AlsoLikeIt? = null)

/** One of To do's filters, with its words: "Personal  ·  10". Null [filter] is All. */
data class FilterChoice(val filter: TodoFilter?, val label: String)

/** Where To do keeps its small choices between launches, under the Android app's keys. Week shares [FILTER]. */
object TodoPrefs {
  const val HIDE_DONE = "hide_done"
  const val FILTER = "todo_filter"

  /** The filter picked last, or null for All. */
  fun filterId(prefs: KeyValues): Long? = prefs.getLong(FILTER)?.takeIf { it != 0L }

  fun saveFilter(prefs: KeyValues, id: Long?) = prefs.putLong(FILTER, id ?: 0L)
}

/** Everything To do shows, worked out from the rows and the phone's date. */
data class TodoState(
  val loaded: Boolean = false,
  val today: LocalDate? = null,
  /** Every row by day, whatever filter or search is on, for the pages that read To do's rows (Home, Waiting on). */
  val groups: List<TodoGroup> = emptyList(),
  /**
   * The rows To do's own page lists: [groups] under the filter picked and the search typed, without the rows that are
   * waiting on someone and not due back yet (a search finds those too).
   */
  val listed: List<TodoGroup> = emptyList(),
  val hideDone: Boolean = false,
  /** How many done rows Hide done would hide on the page as it's filtered. */
  val doneCount: Int = 0,
  val bar: TodoBar? = null,
  /** The calendar events among the rows, by the row's id ([CalendarTodoRow.id]), for their type's name and course. */
  val events: Map<Long, CalendarTodoRow> = emptyMap(),
  /** Typed items that show for a calendar event too, whose menu has Not the same. */
  val matched: Set<Long> = emptySet(),
  /** All, then each filter with its count, for the row across the top. Only All when there are no filters. */
  val filters: List<FilterChoice> = emptyList(),
  /** Every filter there is, Personal first, for the menu's Move to filter. */
  val allFilters: List<TodoFilter> = emptyList(),
  val filter: TodoFilter? = null,
  val search: String = "",
  val selection: RowSelection = RowSelection.None,
  /** Rows whose full text was opened from the menu. */
  val expanded: Set<Long> = emptySet(),
  /** Each listed row's steps that show, by the row's id, in the order they were added. */
  val steps: Map<Long, List<ItemEntity>> = emptyMap(),
  /** Every open item that's waiting on someone, by id. */
  val waiting: Map<Long, Waiting> = emptyMap(),
  /** Whether the Waiting on entry is picked, which shows only waits. */
  val waitingOnly: Boolean = false,
  /** Whether Waiting on has a place among the filters. */
  val offersWaiting: Boolean = false,
) {
  val isEmpty: Boolean get() = loaded && listed.isEmpty()
  val topDate: String get() = today?.let(TodoWords::topDate).orEmpty()
  val hideDoneLabel: String get() = TodoRows.hideDoneLabel(doneCount)

  /** "To do", the filter's name while one is picked, or Waiting on. */
  val title: String get() = if (waitingOnly) WaitingOn.FILTER else filter?.name ?: TodoWords.PAGE_TITLE

  /** "Waiting on  ·  2". */
  val waitingLabel: String get() = WaitingOn.filterLabel(waiting.size)

  /** What the empty page says: a search, a filter, or nothing at all yet. */
  val emptyText: String get() = TodoWords.empty(search, if (waitingOnly) WaitingOn.FILTER else filter?.name)

  /** Every row on the page, steps included, in the order they're shown. */
  val shown: List<ItemEntity> get() = listed.flatMap { group -> group.rows.flatMap { listOf(it) + TodoRows.shownSteps(steps[it.id].orEmpty()) } }

  /** The selected rows, in the order they're shown. */
  val selectedItems: List<ItemEntity> get() = shown.filter { it.id in selection }

  /** Whether a row's full text shows under it: while it's selected, or opened from the menu. */
  fun showsFullText(item: ItemEntity): Boolean = !item.body.isNullOrBlank() && (item.id in selection || item.id in expanded)

  /** Whether Move to filter has anywhere to go. */
  fun canMove(item: ItemEntity): Boolean = !CalendarTodo.isCalendarRow(item.id) && TodoFilters.canMove(item, allFilters)
}

/**
 * To do's screen logic with no UI in it, for any Compose screen to draw: the rows by day from [TodoStore], Hide done,
 * and add, Done and its undo, rename and delete, each followed by the bar that says what happened (with Undo), as on
 * the Android app and the PC. A dose's box is its Took it ([doses]), and [edit] is the add and edit form while it's
 * open. Work runs in [scope], which the screen's owner keeps for as long as the screen lives.
 *
 * With [calendar], the calendars' events are rows here too, under the same days as the PC and Android list them. Their
 * box is Done and their menu is their own ([correct], [remindBefore]); they can't be renamed, edited, deleted or
 * picked with others.
 *
 * With [filters], the page has the PC's filters (All, each calendar and its course groups, Personal and the user's
 * own) and Move to filter; with [waiting], the Waiting on entry, and a row waiting on someone stays off the page
 * until its follow-up day. The search, picking several rows and a row's full text need neither. Hide done and the
 * filter picked are remembered in [prefs]. With [lists], a line such as "add milk to shopping" or "buy milk" goes on a
 * list ([ListCaptureRules]), as on Android. With [budget], "I want headphones for \$80" goes on the wait list ([WantRules]).
 */
class TodoModel(
  private val store: TodoStore,
  private val doses: DoseStore,
  private val scope: CoroutineScope,
  private val calendar: TodoCalendar? = null,
  private val filters: FilterStore? = null,
  private val waiting: WaitingStore? = null,
  private val prefs: KeyValues? = null,
  private val lists: ListsStore? = null,
  private val budget: BudgetStore? = null,
  private val today: () -> LocalDate,
) {
  /** The user's lists' names, so "add sunscreen to packing" can go on Packing. */
  internal val listNames: StateFlow<List<String>>? =
    lists?.observe()?.map { all -> all.map { it.name } }?.stateIn(scope, SharingStarted.Eagerly, emptyList())

  private val hideDone = MutableStateFlow(prefs?.getBoolean(TodoPrefs.HIDE_DONE) ?: false)
  private val bar = MutableStateFlow<TodoBar?>(null)

  /** What only this page knows: what's picked, typed and open. */
  private data class Local(
    val filterId: Long? = null,
    val waitingOnly: Boolean = false,
    val search: String = "",
    val selection: RowSelection = RowSelection.None,
    val expanded: Set<Long> = emptySet(),
  )

  private val local = MutableStateFlow(Local(filterId = prefs?.let(TodoPrefs::filterId)))

  /** The filters, the waits and the typed items that stand in for a calendar event, which decide what the page lists. */
  private class Around(val filters: List<TodoFilter> = emptyList(), val waits: Map<Long, Waiting> = emptyMap(), val standIns: Map<Long, StandIn> = emptyMap())

  private val around: Flow<Around> =
    if (filters == null && waiting == null) flowOf(Around())
    else combine(filters?.observe() ?: flowOf(emptyList()), waiting?.observe() ?: flowOf(emptyMap()), filters?.observeStandIns() ?: flowOf(emptyMap())) { f, w, s -> Around(f, w, s) }
  private val editing = MutableStateFlow<EditModel?>(null)

  // The day the groups were last worked out for. A new one has them worked out again, though no row changed.
  private val checkedDay = MutableStateFlow(today())

  /** The add and edit form, while it's open. */
  val edit: StateFlow<EditModel?> = editing.asStateFlow()

  /** What To do is made of on one day: the typed items, the calendars' events and which typed items stand for one. */
  private class Listed(val typed: List<ItemEntity>, val events: List<CalendarTodoRow> = emptyList(), val matched: Set<Long> = emptySet()) {
    val rows: List<ItemEntity> = typed + events.map { it.toItem() }
  }

  /** The events are picked for a day, so a new day reads its own. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val listed: Flow<Listed> =
    checkedDay.flatMapLatest { day ->
      if (calendar == null) store.observe().map { Listed(it) }
      else combine(store.observe(), calendar.rows(day), calendar.matchedItems) { typed, events, matched -> Listed(typed, events, matched) }
    }

  val state: StateFlow<TodoState> =
    combine(listed, around, hideDone, bar, local) { listed, around, hide, bar, local -> build(listed, around, hide, bar, local) }.stateIn(scope, SharingStarted.Eagerly, TodoState())

  init {
    // Personal is made the first time it's needed, as on the PC, so there's always somewhere to move a row back to.
    if (filters != null) scope.launch { filters.ensurePersonal() }
  }

  private fun build(listed: Listed, around: Around, hide: Boolean, bar: TodoBar?, local: Local): TodoState {
    val day = today()
    val rows = listed.rows
    val events = listed.events.associateBy { it.id }
    val all = around.filters
    val waits = around.waits
    val waitingOnly = local.waitingOnly && waiting != null
    val filter = if (waitingOnly) null else all.firstOrNull { it.id == local.filterId }
    val stepsOf = listed.typed.filter { it.parentItemId != null && !it.canceled }.groupBy { it.parentItemId!! }

    fun filed(item: ItemEntity) = events[item.id]?.let { FiledRow(item.id, null, it.calendarId, it.course) } ?: FiledRow(item.id, item.filterId)
    // The Waiting on entry shows only waits. Anywhere else, one that isn't due yet is left out, unless a search is
    // typed, so it can always be found.
    fun passesWaiting(item: ItemEntity): Boolean {
      val wait = waits[item.id]
      return if (waitingOnly) wait != null else wait == null || wait.isDue(day) || local.search.isNotBlank()
    }
    fun passes(item: ItemEntity): Boolean {
      val at = filed(item)
      return TodoFilters.matches(filter, at.id, at.filterId, at.calendarId, at.course, all, around.standIns) &&
        passesWaiting(item) &&
        TodoFilters.matchesSearch(local.search, item, stepsOf[item.id].orEmpty())
    }

    val visible = TodoRows.visible(rows, day, hide)
    val page = visible.filter(::passes)
    val steps = page.mapNotNull { row -> stepsOf[row.id]?.let { row.id to TodoRows.visibleSteps(it, day, hide) } }.filter { it.second.isNotEmpty() }.toMap()
    val shownIds = page.flatMap { row -> listOf(row.id) + TodoRows.shownSteps(steps[row.id].orEmpty()).map { it.id } }.toSet()
    val open = rows.filter { !it.done && !it.canceled && it.parentItemId == null && it.itemKind.let { kind -> kind != null && kind != ItemKind.Shopping } }
    val counts = TodoFilters.counts(all, open.map(::filed), around.standIns)
    return TodoState(
      loaded = true,
      today = day,
      groups = TodoRows.byDay(visible, day),
      listed = TodoRows.byDay(page, day),
      hideDone = hide,
      doneCount = rows.count { it.parentItemId == null && TodoRows.showsWhenDone(it, day) && passes(it) },
      bar = bar,
      events = events,
      matched = listed.matched,
      filters = listOf(FilterChoice(null, TodoFilters.ALL)) + all.map { FilterChoice(it, TodoFilters.label(it, counts[it.id] ?: 0)) },
      allFilters = all,
      filter = filter,
      search = local.search,
      selection = local.selection.keep(shownIds),
      expanded = local.expanded intersect shownIds,
      steps = steps,
      waiting = waits,
      waitingOnly = waitingOnly,
      offersWaiting = waiting != null,
    )
  }

  /**
   * Looks at the phone's date now. The rows are only read again when one changes, so an app left open past midnight,
   * or brought back to the front the next morning, would keep yesterday as Today: its owner calls this then.
   */
  fun checkDay() {
    checkedDay.value = today()
  }

  /**
   * Adds a typed line, read for its day, time and repeat as the Android app reads it, and says what it made ("Added
   * Dentist to To do, for Fri, Dec 18 at 3:00 PM") with Undo. While one of the user's own filters is open it's filed there. False for a blank line, or one that only gets a hint
   * ("Try a time like 3pm or 15:30."), which leaves the box as it is to fix. "Did I take my meds?" is answered from
   * the taken times kept; one that names nothing marked as a dose is read like anything else typed.
   */
  fun add(text: String): Boolean {
    if (Doses.parseQuestion(text) == null) return addLine(text)
    scope.launch {
      val answer = doses.reply(text)
      if (answer != null) say(answer) else addLine(text)
    }
    return true
  }

  private fun addLine(text: String): Boolean {
    if (lists != null) {
      ListCaptureRules.read(text, listNames?.value.orEmpty(), store.now())?.let { toList ->
        scope.launch {
          val added = lists.addFromCapture(toList)
          say(added.message, if (added.changed) ({ lists.undoAdd(added) }) else null)
        }
        return true
      }
    }
    // "I want headphones for $80" goes on the wait list, as on the PC.
    if (budget != null) {
      WantRules.read(text)?.let { want ->
        scope.launch {
          val parked = budget.park(want)
          say(parked.message) { say(budget.unpark(parked.id)) }
        }
        return true
      }
    }
    // Something added while one of the user's own filters is open is filed there, so it lands where it's looked for.
    val filed = state.value.filter?.takeIf { it.source == FilterSource.Custom }?.id
    suspend fun put(capture: Capture) = store.add(capture).also { if (filed != null) filters?.file(it.id, filed) }

    // "dentist friday 3pm and gym saturday at 9am" is two things, each added with its own day and time, as on the PC.
    QuickCapture.parseApart(text, store.now())?.let { several ->
      scope.launch {
        val added = several.map { put(it) }
        say(several.joinToString(". ") { it.confirmation }) { added.forEach { store.delete(it.id) } }
      }
      return true
    }
    return when (val result = QuickCapture.parseWhole(text, store.now())) {
      CaptureResult.Empty -> false
      is CaptureResult.Hint -> {
        say(result.message)
        false
      }
      is CaptureResult.Added -> {
        scope.launch {
          val added = put(result.capture)
          say(listOfNotNull(result.capture.confirmation, result.more).joinToString(". ")) { store.delete(added.id) }
        }
        true
      }
    }
  }

  /**
   * The box: Done for an open row, and the box again takes Done back. A dose's box is its Took it, kept once for its
   * day, with no Undo, as on the PC; a second one says when it was already marked.
   */
  fun toggleDone(item: ItemEntity) {
    scope.launch { toggle(item) }
  }

  internal suspend fun toggle(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return toggleEvent(item)
    if (item.done) {
      val reopened = store.reopen(item.id) ?: return
      say(TodoWords.reopened(reopened.title)) { store.finish(reopened.id) }
      return
    }
    if (Doses.isDose(item)) {
      doses.catchUp()
      doses.take(item.id)?.let { return say(it.text) }
    }
    val done = store.finish(item.id) ?: return
    say(TodoWords.markedDone(done.title)) { store.reopen(done.id) }
  }

  /** Done on a calendar event, or open again, each with Undo, as on Android. */
  private suspend fun toggleEvent(row: ItemEntity) {
    val events = calendar ?: return
    val id = CalendarTodo.occurrenceId(row.id)
    val done = !row.done
    events.setDone(id, done)
    say(if (done) TodoWords.markedDone(row.title) else TodoWords.reopened(row.title)) { events.setDone(id, !done) }
  }

  // A calendar event's menu.

  /** What is this?: every occurrence of the row's series is [type] from now on, or hidden when [type] is null. */
  fun correct(row: ItemEntity, type: EventType?) = fix(row) { it.correct(CalendarTodo.occurrenceId(row.id), type) }

  /** Remind me before: one reminder for every occurrence of the series, in place of its type's own, or none. */
  fun remindBefore(row: ItemEntity, minutes: Int?) = fix(row) { it.remindBefore(CalendarTodo.occurrenceId(row.id), minutes) }

  /** The series' own Remind me before, for the menu's No reminder. Null when it has none. */
  suspend fun seriesRemindBefore(row: ItemEntity): Int? = calendar?.takeIf { CalendarTodo.isCalendarRow(row.id) }?.seriesRemindBefore(CalendarTodo.occurrenceId(row.id))

  /** Not the same: the typed item and the calendar event it matched show on their own, for good. */
  fun notTheSame(item: ItemEntity) {
    scope.launch { calendar?.notTheSame(item.id, item.title)?.let(::say) }
  }

  private fun fix(row: ItemEntity, change: suspend (TodoCalendar) -> CorrectionReply?) {
    val events = calendar?.takeIf { CalendarTodo.isCalendarRow(row.id) } ?: return
    scope.launch { change(events)?.let(::say) }
  }

  private fun say(reply: CorrectionReply) {
    bar.value = TodoBar(reply.text, reply.undo, reply.also)
  }

  /** The bar's second action: the bar goes, and what it did shows in its place. */
  fun runAlso() {
    val also = bar.value?.also ?: return
    bar.value = null
    scope.launch { say(also.run()) }
  }

  /** Mark as a dose, or Not a dose. */
  fun setDose(item: ItemEntity, dose: Boolean) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch { say(doses.setDose(item.id, dose)) }
  }

  /** Opens the add form, or the Edit form for the item with [id]. */
  fun openEdit(id: Long = 0) {
    if (CalendarTodo.isCalendarRow(id)) return
    editing.value = EditModel(store, this, scope, id) { closed -> editing.compareAndSet(closed, null) }
  }

  fun rename(item: ItemEntity, title: String) {
    if (CalendarTodo.isCalendarRow(item.id) || title.isBlank() || title.trim() == item.title) return
    scope.launch {
      val before = store.find(item.id) ?: return@launch
      // Saved twice (Done on the keyboard tapped twice): the bar's Undo stays the first one's, back to the old name.
      if (before.title == title.trim()) return@launch
      val renamed = store.rename(item.id, title) ?: return@launch
      say(TodoWords.renamed(renamed.title)) { store.restore(before) }
    }
  }

  fun delete(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch {
      val deleted = store.delete(item.id) ?: return@launch
      say(TodoWords.deleted(deleted.item.title)) { store.undoDelete(deleted) }
    }
  }

  fun setHideDone(hide: Boolean) {
    prefs?.putBoolean(TodoPrefs.HIDE_DONE, hide)
    hideDone.value = hide
  }

  // Filters and search.

  /** Looking around, such as picking a filter: a plain message goes, and a way back stays, since nothing changed. */
  private fun lookedAround() {
    if (bar.value?.undo == null) bar.value = null
  }

  /** Picks a filter, or All with null. It's remembered, and Week shows the same one. */
  fun pickFilter(filter: TodoFilter?) {
    prefs?.let { TodoPrefs.saveFilter(it, filter?.id) }
    local.update { it.copy(filterId = filter?.id, waitingOnly = false, selection = RowSelection.None) }
    lookedAround()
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
    val made = filters?.create(name) ?: return null
    made.filter?.let {
      pickFilter(it)
      // Something changed, so an older message's Undo may no longer hold.
      closeBar()
    }
    return made.problem
  }

  /** Removes one of the user's own filters, with Undo. Its items show under Personal. */
  fun removeFilter(filter: TodoFilter) {
    val filing = filters ?: return
    scope.launch {
      if (!filing.remove(filter.id)) return@launch
      if (local.value.filterId == filter.id) pickFilter(null)
      val personal = state.value.allFilters.firstOrNull { it.source == FilterSource.Personal }?.name ?: TodoFilters.PERSONAL
      say(TodoFilters.removed(filter, personal)) { filing.restore(filter.id) }
    }
  }

  /** Files a row under another filter, or back under Personal. */
  fun moveToFilter(item: ItemEntity, filter: TodoFilter) {
    val filing = filters ?: return
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch { if (filing.file(item.id, filter.id.takeIf { filter.source == FilterSource.Custom })) say(TodoFilters.moved(item.title, filter)) }
  }

  // Picking rows.

  /** A tap on a row's words: it's picked alone (which shows a long capture's whole text), or let go. */
  fun tapRow(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    local.update { it.copy(selection = it.selection.tap(item.id)) }
  }

  /** A long press on a row, which starts picking several. */
  fun longPressRow(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    local.update { it.copy(selection = it.selection.longPress(item.id)) }
  }

  fun clearSelection() = local.update { it.copy(selection = RowSelection.None) }

  /** Show full text and Hide full text, from the menu. */
  fun toggleFullText(item: ItemEntity) = local.update { it.copy(expanded = if (item.id in it.expanded) it.expanded - item.id else it.expanded + item.id) }

  // One row's Reschedule and Stop reminders.

  /** Moves a row to a new day, and to [time] when one was picked. Undo puts it back as it was. */
  fun reschedule(item: ItemEntity, date: LocalDate, time: LocalTime? = null) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch {
      val before = store.snapshot(item.id) ?: return@launch
      val moved = store.reschedule(item.id, date, time) ?: return@launch
      say(TodoWords.moved(moved.title, date, moved.dueAt)) { store.restore(before) }
    }
  }

  fun stopReminders(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch {
      val before = store.snapshot(item.id) ?: return@launch
      store.stopReminders(item.id) ?: return@launch
      say(TodoWords.noMoreReminders(item.title)) { store.restore(before) }
    }
  }

  // Several rows, each through the same path as its own menu, with one Undo for all of them.

  /** A dose among them is its Took it, kept as taken with no Undo, so Undo puts back only the others. */
  fun finishSeveral() {
    val items = state.value.selectedItems.filter { !it.done }
    clearSelection()
    scope.launch {
      val (dosed, others) = items.partition { Doses.isDose(it) }
      if (dosed.isNotEmpty()) doses.catchUp()
      val replies = dosed.mapNotNull { doses.take(it.id) }
      val finished = others.filter { store.finish(it.id) != null }
      val count = finished.size + replies.count { it.recorded }
      when {
        count == 0 -> replies.lastOrNull()?.let { say(it.text) }
        finished.isEmpty() -> say(RowActions.markedSeveral(count))
        else -> say(RowActions.markedSeveral(count)) { finished.forEach { store.reopen(it.id) } }
      }
    }
  }

  fun deleteSeveral() {
    val items = state.value.selectedItems
    clearSelection()
    scope.launch {
      val deleted = items.mapNotNull { store.delete(it.id) }
      if (deleted.isEmpty()) return@launch
      say(RowActions.deletedSeveral(deleted.size)) { deleted.forEach { store.undoDelete(it) } }
    }
  }

  /** Moves every selected row to [date], each keeping its own time. */
  fun rescheduleSeveral(date: LocalDate) {
    val items = state.value.selectedItems.filter { !it.done }
    clearSelection()
    scope.launch {
      val before = items.mapNotNull { store.snapshot(it.id) }
      val moved = before.filter { store.reschedule(it.item.id, date) != null }
      if (moved.isEmpty()) return@launch
      say(RowActions.movedSeveral(moved.size, date)) { moved.forEach { store.restore(it) } }
    }
  }

  /** The bar's Undo: takes back the change it was about, once. */
  fun undo() {
    val undo = bar.value?.undo ?: return
    bar.value = null
    scope.launch { undo() }
  }

  fun closeBar() {
    bar.value = null
  }

  /** Shows [text] on the bar, with Undo when it can be taken back. */
  fun say(text: String, undo: (suspend () -> Unit)? = null) {
    bar.value = TodoBar(text, undo)
  }
}
