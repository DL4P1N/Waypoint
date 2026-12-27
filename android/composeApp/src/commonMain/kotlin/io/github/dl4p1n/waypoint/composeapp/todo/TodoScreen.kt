package io.github.dl4p1n.waypoint.composeapp.todo

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.DayPicking
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.calmColor
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.todo.RescheduleChoice
import io.github.dl4p1n.waypoint.todo.Reschedule
import io.github.dl4p1n.waypoint.todo.RowAction
import io.github.dl4p1n.waypoint.todo.RowActionGroup
import io.github.dl4p1n.waypoint.todo.RowActions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.composeapp.localNow
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointColors
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.sessions.SessionCard
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.sessions.SessionStatus
import io.github.dl4p1n.waypoint.suggest.SuggestionModel
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.BarNote
import io.github.dl4p1n.waypoint.composeapp.ui.CaptureBar
import io.github.dl4p1n.waypoint.composeapp.ui.DoneBox
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.Figure
import io.github.dl4p1n.waypoint.composeapp.ui.Figures
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.PlusGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.SubHeading
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.composeapp.waiting.StillWaitingMenu
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingForm
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.waiting.rememberCopyFollowUp
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.history.HistoryRules
import io.github.dl4p1n.waypoint.todo.EditWords
import io.github.dl4p1n.waypoint.todo.TodoBar
import io.github.dl4p1n.waypoint.todo.TodoGroup
import io.github.dl4p1n.waypoint.todo.TodoMark
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoState
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * To do on the iPhone, laid out as the Android app's To do: the top bar ("To do", today's date), the Light title (the
 * filter's name while one is picked), the figures strip (what's left today and the next thing at a time), the filters
 * across the page and the search box, then the rows by day, each day a panel under its heading (Scheduled first), with
 * Hide done on the first heading. The Undo bar sits over the capture box at the bottom. A row is its done box (a
 * dose's is its Took it), its title with the detail line, when it is on the right, and the ⋯; its steps sit under it,
 * the done ones and the next open one. The + beside the date and Edit open the form ([EditScreen]), which the shell
 * shows over the page; due today or overdue gets a red bar, an exam coming up a white one. The logic is the shared
 * TodoModel.
 *
 * A tap on a row's words picks it, which shows a long capture's whole text, and a long press starts picking several:
 * the bar over the list then says how many, and its ⋯ (or a picked row's) marks them done, moves them or deletes them
 * together, with one Undo.
 *
 * The ⋯ is the PC's row menu ([RowMenu]), as Android's. With [waiting], it also has Android's Waiting on lines:
 * Waiting on someone... for an open task or deadline, and for one that's waiting, Copy follow-up draft, Still waiting
 * and Not waiting anymore; a waiting row says who it's waiting on and until when.
 *
 * The calendars' events are rows here too, with the ⋯ of their own Android has ([EventMenu]): their name and date come
 * from the calendar, so they aren't renamed, edited, deleted or picked here.
 *
 * [suggestion] is what to do next, at the top as on Android ([SuggestionArea]); [onSaveSpot] opens Save my spot, whose
 * button is the last of the suggestion's row. [onFilter] hears each filter picked, so Week can show the same one. With
 * [sessions], the ⋯ has Start now and Start with a tiny step, and the session card sits over the suggestion.
 */
@Composable
fun TodoScreen(
  model: TodoModel,
  topBar: PageBar,
  waiting: WaitingModel? = null,
  onSaveSpot: (() -> Unit)? = null,
  onFilter: (TodoFilter?) -> Unit = {},
  sessions: SessionModel? = null,
  suggestion: SuggestionModel? = null,
) {
  val state by model.state.collectAsState()
  val waitState = waiting?.state?.collectAsState()?.value
  val waits = waitState?.byItem ?: state.waiting
  var menuFor by remember { mutableStateOf<RowPick?>(null) }
  var severalFor by remember { mutableStateOf<SeveralSub?>(null) }
  var eventFor by remember { mutableStateOf<EventPick?>(null) }
  var renaming by remember { mutableStateOf<ItemEntity?>(null) }
  var waitFormFor by remember { mutableStateOf<ItemEntity?>(null) }
  var stillFor by remember { mutableStateOf<Waiting?>(null) }
  var dayFor by remember { mutableStateOf<DayAsk?>(null) }
  var newFilter by remember { mutableStateOf(false) }
  var filterMenuFor by remember { mutableStateOf<TodoFilter?>(null) }
  // Coming back to To do: the time has moved on, and what was passed on a while ago may be up for offer again.
  LaunchedEffect(suggestion) { suggestion?.refresh() }
  val copy = waiting?.let { rememberCopyFollowUp(it) }
  // One bar at a time: the newest news, To do's or Waiting on's, closes the other.
  LaunchedEffect(waitState?.bar) { if (waitState?.bar != null) model.closeBar() }
  LaunchedEffect(state.bar) { if (state.bar != null) waiting?.closeBar() }
  val colors = WaypointTheme.colors
  val now by produceState(localNow()) {
    while (true) {
      delay(30_000)
      value = localNow()
    }
  }
  val today = state.today ?: now.date
  val pickFilter: (TodoFilter?) -> Unit = { filter ->
    model.pickFilter(filter)
    onFilter(filter)
  }
  val rows =
    RowCalls(
      onToggle = model::toggleDone,
      onTap = model::tapRow,
      onLongPress = model::longPressRow,
      onMenu = { item ->
        when {
          item.id in state.events -> eventFor = EventPick(item)
          state.selection.isSeveral(item.id) -> severalFor = SeveralSub.Main
          else -> {
            // A row outside the selection means this row on its own.
            model.clearSelection()
            menuFor = RowPick(item)
          }
        }
      },
    )

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(TodoWords.TO_DO) {
        if (state.topDate.isNotEmpty()) BarNote(state.topDate)
        SquareButton(EditWords.ADD_WITH_DETAILS, { model.openEdit() }, Modifier.size(48.dp)) { PlusGlyph() }
      }
      Reveal(state.selection.picking) { SelectionBar(state.selection.count) { severalFor = SeveralSub.Main } }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") { Changing(state.title) { PageTitle(it) } }
        if (state.loaded) item(key = "figures") { Figures(figures(state, now, state.listed), calmItem().padding(top = 14.dp)) }
        if (sessions != null) item(key = "session") { SessionCard(sessions) }
        // The suggestion and its buttons, Save my spot among them; without one, Save my spot is on its own.
        if (state.loaded && suggestion != null) {
          item(key = "suggestion") { SuggestionArea(suggestion, onSaveSpot, calmItem()) }
        } else if (state.loaded && onSaveSpot != null) {
          item(key = "save-spot") {
            Row(calmItem().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)) { OutlinedButton(SavedSpots.TITLE, onSaveSpot, small = true) }
          }
        }
        if (state.filters.size > 1) {
          item(key = "filters") {
            FilterRow(state, calmItem(), onPick = pickFilter, onWaiting = model::pickWaiting, onNew = { newFilter = true }, onMenu = { filterMenuFor = it })
          }
        }
        if (state.loaded) item(key = "search") { SearchBox(state.search, model::setSearch, calmItem()) }
        if (state.isEmpty) item(key = "empty") { EmptyLine(state.emptyText, calmItem().padding(top = 16.dp)) }
        state.listed.forEachIndexed { index, group ->
          val toggle: (@Composable RowScope.() -> Unit)? = if (index == 0) ({ HideDone(state, model::setHideDone) }) else null
          groupItems(group, state, toggle, waits, rows)
        }
      }
      // Waiting on's own bar, after a change from the ⋯.
      Appearing(waitState?.bar?.takeIf { state.bar == null }) { bar -> UndoBar(bar.text, showUndo = false, onUndo = {}, onClose = { waiting?.closeBar() }) }
      Appearing(state.bar) { bar -> TodoUndoBar(bar, model) }
      CaptureBar(TodoWords.CAPTURE_HINT, onAdd = model::add, description = "Add to To do", multiLine = true)
    }

    EventMenu(eventFor, model, onSub = { eventFor = it }, onClose = { eventFor = null })
    RowMenu(
      menuFor,
      state,
      model,
      today,
      wait = { item -> waits[item.id]?.takeIf { waiting != null } },
      waiting = waiting,
      sessions = sessions,
      onSub = { menuFor = it },
      onRename = { renaming = it },
      onPickDay = { item -> dayFor = DayAsk(PickDayRequest(item.title, item.dueOn ?: today, item.dueAt, asksForTime = Reschedule.asksForTime(item)), item) },
      onWaitForm = { waitFormFor = it },
      onCopyDraft = { wait -> copy?.invoke(wait) },
      onStillWaiting = { stillFor = it },
      onClose = { menuFor = null },
    )
    SeveralMenu(
      severalFor,
      state,
      model,
      today,
      onSub = { severalFor = it },
      onPickDay = { items -> dayFor = DayAsk(PickDayRequest(DayPicking.severalTitle(items.size), items.mapNotNull { it.dueOn }.minOrNull() ?: today, asksForTime = false), null) },
      onClose = { severalFor = null },
    )
    ActionMenu(filterMenuFor, { filterMenuFor = null }, heading = { it.name }, options = { filter -> listOf(MenuOption(TodoFilters.REMOVE_FILTER, { model.removeFilter(filter) })) })
    RenameSheet(
      renaming,
      onSave = { item, title ->
        model.rename(item, title)
        renaming = null
      },
      onClose = { renaming = null },
    )
    NewFilterDialog(newFilter, model, onFilter, onClose = { newFilter = false })
    if (waiting != null) {
      WaitingForm(waitFormFor, waiting, onClose = { waitFormFor = null })
      StillWaitingMenu(stillFor, waiting, onClose = { stillFor = null })
    }
    // Last, so it's over whatever asked for it. One row takes the time picked too; several each keep their own.
    PickDayDialog(
      dayFor?.request,
      today,
      onPicked = { date, time ->
        val moving = dayFor?.item
        if (moving != null) model.reschedule(moving, date, time) else model.rescheduleSeveral(date)
      },
      onDismiss = { dayFor = null },
    )
  }
}

/** What a row can ask for. */
private class RowCalls(val onToggle: (ItemEntity) -> Unit, val onTap: (ItemEntity) -> Unit, val onLongPress: (ItemEntity) -> Unit, val onMenu: (ItemEntity) -> Unit)

/** The day picker open for Reschedule's Pick a date...: for [item], or for the selected rows when it's null. */
private class DayAsk(val request: PickDayRequest, val item: ItemEntity?)

/** To do's bar: what happened, Undo, and a correction's "Also for 2 like it" when other series share the title. */
@Composable
internal fun TodoUndoBar(bar: TodoBar, model: TodoModel) {
  UndoBar(bar.text, if (bar.undo != null) "Undo" else null, onAction = model::undo, onClose = model::closeBar, second = bar.also?.label, onSecond = model::runAlso)
}

/**
 * The figures strip, from [groups] (every row, or what To do's page lists under its filter and search): how many open
 * items are due today, and the next one today at a time that hasn't passed (a dash when there's none).
 */
internal fun figures(state: TodoState, now: LocalDateTime, groups: List<TodoGroup> = state.groups): List<Figure> {
  val today = state.today ?: return emptyList()
  val open = groups.flatMap { it.rows }.filter { !it.done && it.dueOn == today }
  val next =
    open
      .filter { item -> item.dueAt.let { it != null && (now.date != today || it >= LocalTime(now.hour, now.minute)) } }
      .minByOrNull { it.dueAt!! }
  val left = Figure(open.size.toString(), "left today")
  if (next == null) return listOf(left, Figure("–", "nothing else at a time today"))
  val (clock, half) = TodoWords.time(next.dueAt!!).split(' ').let { it[0] to it.getOrNull(1) }
  return listOf(left, Figure(clock, "next: ${next.title}", unit = half))
}

/** Hide done, on the first day's heading: the small check box and "Hide 2 done" in quiet words. */
@Composable
private fun HideDone(state: TodoState, onHideDone: (Boolean) -> Unit) {
  Row(
    Modifier.heightIn(min = 44.dp).focusOutline().toggleable(state.hideDone, role = Role.Checkbox, onValueChange = onHideDone).padding(start = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    TickBox(state.hideDone, size = 16.dp)
    Words(state.hideDoneLabel, WaypointTheme.type.labelMedium, color = WaypointTheme.colors.quiet)
  }
}

/**
 * The PC's filter column, laid across the phone as on Android: All, each calendar with its course groups one step in
 * after it, Personal and the user's own, with their counts, then Waiting on and New filter. A long press on one of the
 * user's own opens its menu (Remove filter). Calendars and groups are read-only here.
 */
@Composable
private fun FilterRow(state: TodoState, modifier: Modifier, onPick: (TodoFilter?) -> Unit, onWaiting: () -> Unit, onNew: () -> Unit, onMenu: (TodoFilter) -> Unit) {
  Row(
    modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    state.filters.forEach { choice ->
      val filter = choice.filter
      val picked = !state.waitingOnly && filter?.id == state.filter?.id
      val menu = filter?.takeIf { it.source == FilterSource.Custom }?.let { own -> { onMenu(own) } }
      if (filter?.nested == true) {
        // A course group sits one step in, tied to its calendar by a short rule.
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.width(8.dp).height(1.dp).background(WaypointTheme.colors.rule))
          FilterChip(choice.label, picked, { onPick(filter) }, menu)
        }
      } else {
        FilterChip(choice.label, picked, { onPick(filter) }, menu)
      }
    }
    // The PC's fixed Waiting on entry, after the filters: every wait, due or not.
    if (state.offersWaiting) FilterChip(state.waitingLabel, state.waitingOnly, onWaiting)
    FilterChip(TodoFilters.NEW_FILTER, picked = false, onClick = onNew, quiet = true)
  }
}

/**
 * One of the filters, drawn as a [io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip]: a 1 dp rule frame, and once
 * picked the surface fill, an accent frame and SemiBold words. [onLongClick] opens its menu. A [quiet] one (New
 * filter) is a button rather than a choice.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilterChip(text: String, picked: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, quiet: Boolean = false) {
  val colors = WaypointTheme.colors
  Box(
    Modifier.heightIn(min = 44.dp)
      .focusOutline()
      .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClick?.let { "Filter menu" }, role = if (quiet) Role.Button else Role.Tab)
      .semantics { if (!quiet) selected = picked }
      .background(calmColor(if (picked) colors.surface else colors.surface.copy(alpha = 0f)))
      .border(1.dp, calmColor(if (picked) colors.accent else colors.rule))
      .padding(horizontal = 12.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal), color = if (quiet) colors.secondaryText else colors.text, maxLines = 1)
  }
}

/** Search to do: the rows whose title, or a step's, has every word typed. The ✕ clears it. */
@Composable
private fun SearchBox(search: String, onSearch: (String) -> Unit, modifier: Modifier) {
  // What's typed shows at once; the rows follow when the model has caught up.
  var typed by remember { mutableStateOf(search) }
  val change: (String) -> Unit = {
    typed = it
    onSearch(it)
  }
  Row(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Input(typed, change, Modifier.weight(1f), hint = TodoFilters.SEARCH_HINT, imeAction = ImeAction.Search, capitalization = KeyboardCapitalization.None)
    Reveal(typed.isNotEmpty(), sideways = true) { LinkButton("✕", { change("") }, Modifier.padding(start = 4.dp).size(44.dp), description = "Clear search") }
  }
}

/** While several rows are being picked: how many, and the ⋯ for what to do with them, through which they're let go. */
@Composable
private fun SelectionBar(picked: Int, onMenu: () -> Unit) {
  val colors = WaypointTheme.colors
  // The last count stays on show while the bar folds away.
  val last = remember { intArrayOf(picked) }
  if (picked > 0) last[0] = picked
  val count = last[0]
  Row(
    Modifier.fillMaxWidth().padding(horizontal = PageMargins.Start, vertical = 4.dp).background(colors.surface).border(1.dp, colors.rule),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(TodoWords.selected(count), WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(start = 14.dp).semantics { liveRegion = LiveRegionMode.Polite })
    RowMore("More for $count selected", onMenu)
  }
}

/** One line inside a day's panel: a row, a step under it, or "2 more after this". */
private sealed interface PanelPart {
  val key: Any

  data class Top(val item: ItemEntity) : PanelPart {
    override val key get() = item.id
  }

  data class Step(val item: ItemEntity) : PanelPart {
    override val key get() = item.id
  }

  data class More(val text: String, val parent: Long) : PanelPart {
    override val key get() = "more-$parent"
  }
}

/** [rows] with each one's steps under it: the done ones, the next open one, and how many come after. */
private fun panelParts(rows: List<ItemEntity>, state: TodoState): List<PanelPart> = buildList {
  rows.forEach { row ->
    add(PanelPart.Top(row))
    val steps = state.steps[row.id].orEmpty()
    TodoRows.shownSteps(steps).forEach { add(PanelPart.Step(it)) }
    TodoRows.moreSteps(steps)?.let { add(PanelPart.More(it, row.id)) }
  }
}

/** A day: its heading, then "Scheduled" and its panel, then "To do" and its panel, each sub-heading only when it helps. */
private fun LazyListScope.groupItems(group: TodoGroup, state: TodoState, trailing: (@Composable RowScope.() -> Unit)?, waits: Map<Long, Waiting>, rows: RowCalls) {
  val overdue = group.label == "Overdue"
  fun panel(parts: List<PanelPart>) {
    parts.forEachIndexed { at, part ->
      val last = at == parts.lastIndex
      item(key = part.key) {
        when (part) {
          is PanelPart.Top -> ItemRow(part.item, state, overdue, last, waits[part.item.id], rows, calmItem())
          is PanelPart.Step -> StepRow(part.item, last, rows, calmItem())
          is PanelPart.More ->
            PanelRow(last = last, modifier = calmItem(), padding = PaddingValues(start = StepIndent + 52.dp, end = 14.dp, top = 2.dp, bottom = 8.dp)) {
              Words(part.text, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText)
            }
        }
      }
    }
  }
  item(key = "group-${group.label}") { Box(calmItem()) { GroupHeading(group.label, trailing) } }
  if (group.showsScheduledHeading) item(key = "scheduled-${group.label}") { Box(calmItem()) { SubHeading(TodoWords.SCHEDULED) } }
  panel(panelParts(group.scheduled, state))
  if (group.showsTodoHeading) item(key = "todo-${group.label}") { Box(calmItem()) { SubHeading(TodoWords.TO_DO) } }
  panel(panelParts(group.todo, state))
}

/** How far a step sits in under its row. */
private val StepIndent = 36.dp

/** The bar a row gets: red when it's due today (as Android's Urgent) or overdue, white for an exam soon, else none. */
internal fun markColor(item: ItemEntity, today: LocalDate?, colors: WaypointColors): Color? {
  if (item.done || today == null) return null
  val mark = TodoRows.mark(item, today)
  return when {
    !mark.standsOut -> null
    mark == TodoMark.Soon -> colors.soon
    else -> colors.urgent
  }
}

/** When, on the row's right: its time, or for an overdue row the day it was due. */
private fun whenText(item: ItemEntity, overdue: Boolean): String? =
  if (overdue) item.dueOn?.let(TodoWords::day) else item.dueAt?.let(TodoWords::time)

/**
 * A row in its day's panel: the bar, the box, the title (SemiBold when marked, grey and crossed out when done) with
 * its detail line, when on the right, and the ⋯. Only the box finishes a row. A tap on the words picks the row, with a
 * faint accent fill, and shows a long capture's whole text; a long press picks several. A calendar's event isn't
 * picked.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(item: ItemEntity, state: TodoState, overdue: Boolean, last: Boolean, wait: Waiting?, rows: RowCalls, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val today = state.today
  val event = state.events[item.id]
  val mark = markColor(item, today, colors)
  val picked = item.id in state.selection
  // As on Android, the wait comes after the rest: "Waiting on Prof. Quill until Thu, Nov 12".
  val detail = listOfNotNull(TodoRows.underTitle(item, event).ifEmpty { null }, WaitingOn.detail(wait)).joinToString("  ·  ")
  // The box says the whole row, the bar's meaning too ("Overdue", "Due today"), since the bar is only seen.
  val spoken = TodoRows.spokenName(item.title, detail, whenText(item, overdue), today?.let { TodoRows.mark(item, it) })
  val fill = calmColor(if (picked) lerp(colors.surface, colors.accent, 0.22f) else colors.surface)
  val pick =
    if (event == null) {
      Modifier.combinedClickable(
        onClick = { rows.onTap(item) },
        onClickLabel = if (picked) "Let go" else "Pick",
        onLongClick = { rows.onLongPress(item) },
        onLongClickLabel = "Pick several",
      )
        .semantics { selected = picked }
    } else {
      Modifier
    }
  PanelRow(last = last, modifier = modifier, mark = mark, fill = fill, padding = PaddingValues(start = 4.dp, end = 0.dp)) {
    Box(
      Modifier.size(44.dp)
        .focusOutline()
        .toggleable(value = item.done, role = Role.Checkbox, onValueChange = { rows.onToggle(item) })
        .semantics {
          contentDescription = spoken
          stateDescription = if (item.done) "Done" else "Not done"
        },
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done)
    }
    Column(Modifier.weight(1f).heightIn(min = 48.dp).then(pick).padding(start = 8.dp, top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.Center) {
      // A row done turns quiet calmly.
      Words(
        item.title,
        WaypointTheme.type.bodyLarge.copy(fontWeight = if (mark != null) FontWeight.SemiBold else FontWeight.Normal),
        color = calmColor(if (item.done) colors.finished else colors.text),
        strike = item.done,
      )
      if (detail.isNotEmpty()) Words(detail, WaypointTheme.type.bodyMedium, Modifier.padding(top = 2.dp), color = colors.secondaryText)
      Reveal(state.showsFullText(item)) { Words(item.body.orEmpty().trim(), WaypointTheme.type.bodyMedium, Modifier.padding(top = 4.dp), color = colors.secondaryText) }
    }
    RowEnd(whenText(item, overdue))
    RowMore("More for ${item.title}") { rows.onMenu(item) }
  }
}

/** A step under its row: indented, with no bar, a smaller box and title, and a ⋯ of its own. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StepRow(step: ItemEntity, last: Boolean, rows: RowCalls, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  PanelRow(last = last, modifier = modifier, padding = PaddingValues(start = 4.dp + StepIndent, end = 0.dp)) {
    Box(
      Modifier.size(44.dp)
        .focusOutline()
        .toggleable(value = step.done, role = Role.Checkbox, onValueChange = { rows.onToggle(step) })
        .semantics {
          contentDescription = "Step, ${step.title}"
          stateDescription = if (step.done) "Done" else "Not done"
        },
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = step.done, size = 18.dp)
    }
    Words(
      step.title,
      WaypointTheme.type.bodyLarge.copy(fontSize = 15.sp),
      Modifier.weight(1f).padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
      color = calmColor(if (step.done) colors.finished else colors.text),
      strike = step.done,
    )
    RowMore("More for ${step.title}") { rows.onMenu(step) }
  }
}

/** A row whose ⋯ is open, and which of its lists shows. */
private data class RowPick(val item: ItemEntity, val sub: RowSub = RowSub.Main)

private enum class RowSub { Main, Reschedule, Filters }

/** The several-rows menu's lists. */
private enum class SeveralSub { Main, Reschedule }

/**
 * The row's ⋯ for [pick], while it isn't null: a sheet sliding up from the bottom, in the PC's order and words
 * ([RowActions]) as Android's: doing it, changing it, its wait's follow-up, copying it, and Delete last, each part set
 * apart by a rule. Reschedule and Move to filter swap the menu for their own short lists. One that shows for a
 * calendar event too ends with Not the same. Without [waiting] the menu has no Waiting on lines.
 */
@Composable
private fun BoxScope.RowMenu(
  pick: RowPick?,
  state: TodoState,
  model: TodoModel,
  today: LocalDate,
  wait: (ItemEntity) -> Waiting?,
  waiting: WaitingModel?,
  sessions: SessionModel?,
  onSub: (RowPick) -> Unit,
  onRename: (ItemEntity) -> Unit,
  onPickDay: (ItemEntity) -> Unit,
  onWaitForm: (ItemEntity) -> Unit,
  onCopyDraft: (Waiting) -> Unit,
  onStillWaiting: (Waiting) -> Unit,
  onClose: () -> Unit,
) {
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  val session = sessions?.state?.collectAsState()?.value?.session
  ActionMenu(
    pick,
    onClose,
    heading = { it.item.title },
    options = { shown ->
      val item = shown.item
      when (shown.sub) {
        RowSub.Reschedule ->
          RescheduleChoice.entries.map { choice ->
            MenuOption(choice.label, { RowActions.dateFor(choice, today)?.let { model.reschedule(item, it) } ?: onPickDay(item) })
          }
        RowSub.Filters -> TodoFilters.moveChoices(item.filterId, state.allFilters).map { filter -> MenuOption(filter.name, { model.moveToFilter(item, filter) }) }
        RowSub.Main -> {
          val waitingOn = wait(item)
          val dose = Doses.isDose(item)
          var before: RowActionGroup? = null
          val paused = session?.status == SessionStatus.Paused && session.itemId == item.id
          RowActions.forItem(item, canMove = state.canMove(item), waiting = waitingOn != null, start = sessions != null && !dose, paused = paused)
            .filter { waiting != null || it != RowAction.WaitOn }
            .map { action ->
              val group = RowActions.groupOf(action)
              val starts = before != null && group != before
              before = group
              val words = RowActions.label(action, expanded = item.id in state.expanded, dose = dose) + if (RowActions.hasSubmenu(action)) " ›" else ""
              MenuOption(
                words,
                {
                  when (action) {
                    RowAction.Done, RowAction.Reopen -> model.toggleDone(item)
                    RowAction.Reschedule -> onSub(RowPick(item, RowSub.Reschedule))
                    RowAction.Rename -> onRename(item)
                    RowAction.Edit -> model.openEdit(item.id)
                    RowAction.Dose -> model.setDose(item, !dose)
                    RowAction.MoveToFilter -> onSub(RowPick(item, RowSub.Filters))
                    RowAction.StopReminders -> model.stopReminders(item)
                    RowAction.WaitOn -> onWaitForm(item)
                    RowAction.CopyDraft -> waitingOn?.let(onCopyDraft)
                    RowAction.StillWaiting -> waitingOn?.let(onStillWaiting)
                    RowAction.NotWaiting -> waiting?.stop(item.id)
                    RowAction.FullText -> model.toggleFullText(item)
                    RowAction.Copy -> {
                      clipboard.setText(AnnotatedString(item.title))
                      model.say(TodoWords.copied(item.title))
                    }
                    RowAction.Delete -> model.delete(item)
                    RowAction.PickUp -> sessions?.resume()
                    RowAction.Start -> sessions?.start(item.id)
                    RowAction.SmallerStep -> sessions?.start(item.id, tinyStep = true)
                    // This didn't help isn't offered here.
                    RowAction.DidntHelp -> Unit
                  }
                },
                startsGroup = starts,
              )
            } +
            listOfNotNull(MenuOption(CalendarCorrections.NOT_THE_SAME, { model.notTheSame(item) }, startsGroup = true).takeIf { item.id in state.matched })
        }
      }
    },
  )
}

/**
 * The menu for several selected rows, while [sub] isn't null: Mark N done, Reschedule N and Delete N, each running
 * every row through its own path with one Undo for all of them, then Clear selection.
 */
@Composable
private fun BoxScope.SeveralMenu(
  sub: SeveralSub?,
  state: TodoState,
  model: TodoModel,
  today: LocalDate,
  onSub: (SeveralSub) -> Unit,
  onPickDay: (List<ItemEntity>) -> Unit,
  onClose: () -> Unit,
) {
  ActionMenu(
    sub,
    onClose,
    heading = { TodoWords.selected(state.selection.count) },
    options = { shown ->
      val items = state.selectedItems
      when (shown) {
        SeveralSub.Reschedule ->
          RescheduleChoice.entries.map { choice -> MenuOption(choice.label, { RowActions.dateFor(choice, today)?.let(model::rescheduleSeveral) ?: onPickDay(items) }) }
        SeveralSub.Main ->
          RowActions.forSeveral(items).map { action ->
            when (action) {
              RowAction.Done -> MenuOption(RowActions.labelForSeveral(action, items.size), model::finishSeveral)
              RowAction.Reschedule -> MenuOption(RowActions.labelForSeveral(action, items.size) + " ›", { onSub(SeveralSub.Reschedule) })
              else -> MenuOption(RowActions.labelForSeveral(action, items.size), model::deleteSeveral)
            }
          } + MenuOption(RowActions.CLEAR_SELECTION, { model.clearSelection() }, startsGroup = true)
      }
    },
  )
}

/** The PC's New filter window while [open]: a name such as Work, and Add. A name already used is said under the box. */
@Composable
private fun BoxScope.NewFilterDialog(open: Boolean, model: TodoModel, onMade: (TodoFilter?) -> Unit, onClose: () -> Unit) {
  CenterDialog(open, onClose, heading = TodoFilters.NEW_FILTER) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val add: () -> Unit = {
      scope.launch {
        problem = model.createFilter(name)
        if (problem == null) {
          // The new one is open now, so Week shows it too.
          onMade(model.state.value.allFilters.firstOrNull { it.source == FilterSource.Custom && it.name == name.trim() })
          onClose()
        }
      }
    }
    Field(
      name,
      {
        name = it
        problem = null
      },
      Modifier.fillMaxWidth().focusRequester(focus),
      hint = TodoFilters.NAME_HINT,
      problem = problem,
      onAction = { if (name.isNotBlank()) add() },
    )
    DialogButtons(TodoFilters.ADD, add, onClose, confirmEnabled = name.isNotBlank())
  }
}

/** A calendar event whose ⋯ is open, and which of its lists shows. */
private data class EventPick(val item: ItemEntity, val sub: EventSub = EventSub.None)

private sealed interface EventSub {
  data object None : EventSub

  data object Types : EventSub

  /** Remind me before's choices. [current] is the series' own, null when it has none, for No reminder. */
  data class Remind(val current: Int?) : EventSub
}

/**
 * A calendar event's ⋯, in Android's order: Mark done (or Reopen), What is this? (its type, or Hide this series),
 * Remind me before and Copy title. The two with choices swap the menu for them, as on Week.
 */
@Composable
private fun BoxScope.EventMenu(pick: EventPick?, model: TodoModel, onSub: (EventPick) -> Unit, onClose: () -> Unit) {
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  val scope = rememberCoroutineScope()
  ActionMenu(
    pick,
    onClose,
    heading = { it.item.title },
    options = { shown ->
      val item = shown.item
      when (val sub = shown.sub) {
        EventSub.None ->
          listOf(
            MenuOption(if (item.done) "Reopen" else "Mark done", { model.toggleDone(item) }),
            MenuOption("${CalendarCorrections.WHAT_IS_THIS} ›", { onSub(EventPick(item, EventSub.Types)) }, startsGroup = true),
            MenuOption("${CalendarCorrections.REMIND_BEFORE} ›", { scope.launch { onSub(EventPick(item, EventSub.Remind(model.seriesRemindBefore(item)))) } }),
            MenuOption(HistoryRules.COPY_TITLE, {
              clipboard.setText(AnnotatedString(item.title))
              model.say(TodoWords.copied(item.title))
            }),
          )
        EventSub.Types ->
          CalendarCorrections.TYPES.map { type -> MenuOption(CalendarCorrections.name(type), { model.correct(item, type) }) } +
            MenuOption(CalendarCorrections.HIDE_SERIES, { model.correct(item, null) }, startsGroup = true)
        is EventSub.Remind ->
          CalendarCorrections.REMIND_CHOICES.map { minutes -> MenuOption(CalendarCorrections.remindChoice(minutes), { model.remindBefore(item, minutes) }) } +
            listOfNotNull(MenuOption(CalendarCorrections.NO_REMINDER, { model.remindBefore(item, null) }, startsGroup = true).takeIf { sub.current != null })
      }
    },
  )
}

/** Rename [item], while it isn't null: the title in a box with the keyboard up, Save and Cancel, as Android's rename. */
@Composable
private fun BoxScope.RenameSheet(item: ItemEntity?, onSave: (ItemEntity, String) -> Unit, onClose: () -> Unit) {
  CenterDialog(item, onClose, heading = { "Rename" }) { shown ->
    var field by remember(shown.id) { mutableStateOf(TextFieldValue(shown.title, TextRange(shown.title.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(shown.id) { focus.requestFocus() }
    Input(field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus), description = "Title", onAction = { onSave(shown, field.text) })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      FlatButton("Cancel", onClose)
      FlatButton("Save", { onSave(shown, field.text) }, main = true)
    }
  }
}
