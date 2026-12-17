package io.github.dl4p1n.waypoint.ui.todo

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.calmColor
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import io.github.dl4p1n.waypoint.ui.common.Arrivals
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroup
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemMark
import io.github.dl4p1n.waypoint.core.ItemMarks
import io.github.dl4p1n.waypoint.core.ItemRow
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.core.SetupLine
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.core.NEW_FILTER
import io.github.dl4p1n.waypoint.core.SEARCH_HINT
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.ui.common.DoneBox
import io.github.dl4p1n.waypoint.ui.common.RowBar
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import io.github.dl4p1n.waypoint.ui.common.TouchTarget
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.panelRow
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.LocalPageShown
import io.github.dl4p1n.waypoint.ui.common.MarkBar
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.PageTitle
import io.github.dl4p1n.waypoint.ui.common.SectionHeading
import io.github.dl4p1n.waypoint.ui.common.SubHeading
import io.github.dl4p1n.waypoint.ui.common.TickBox
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.core.calendar.CalendarFollow
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.PressShape
import io.github.dl4p1n.waypoint.ui.theme.WaypointColors
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/** Test tags, so UI tests find controls the way TalkBack does, by what they are. */
object TodoTags {
  const val LIST = "todo-list"
  const val QUIET_WEEK = "calendar-quiet-week"
  const val WHAT_IS_THIS = "calendar-what-is-this"
  const val HIDE_SERIES = "calendar-hide-series"
  const val NOT_THE_SAME = "calendar-not-the-same"
  const val REMIND_BEFORE = "calendar-remind-before"
  const val NO_REMINDER = "calendar-no-reminder"

  /** A Remind me before choice, by its minutes (-1 for the evening before). */
  fun remind(minutes: Int) = "calendar-remind-$minutes"

  /** A type in What is this?. */
  fun type(type: io.github.dl4p1n.waypoint.core.calendar.EventType) = "calendar-type-${type.name}"

  const val TOP_DATE = "todo-date"
  const val CAPTURE = "quick-capture"
  const val CAPTURE_SEND = "quick-capture-send"
  const val ADD = "add-with-details"
  const val HIDE_DONE = "hide-done"
  const val SEARCH = "search-to-do"
  const val NEW_FILTER = "new-filter"
  const val WAITING = "filter-waiting"
  const val SELECTION_BAR = "selection-bar"
  const val SELECTION_MENU = "selection-menu"
  const val SETUP_CARD = "setup-card"
  const val DIALOG_FIELD = "dialog-field"
  const val EMPTY = "todo-empty"

  fun checkbox(id: Long) = "done-$id"

  fun menu(id: Long) = "menu-$id"

  /** A row's words: tap to pick it, long press to pick several. */
  fun row(id: Long) = "row-$id"

  fun mark(id: Long) = "mark-$id"

  /** A filter's choice: "filter-all", or "filter-" and its id. */
  fun filter(key: String) = "filter-$key"
}

/** What a row can ask for. */
class RowCallbacks(
  val onToggleDone: (Item) -> Unit,
  val onTap: (Item) -> Unit,
  val onLongPress: (Item) -> Unit,
  val menu: @Composable (Item) -> Unit = {},
)

/**
 * To do wired to its ViewModel. [onOpen] opens an item in Edit, from the menu's Edit. [topNote] is the one-time
 * permission card. [menu] is each row's ⋯, by default the PC's row menu. [onAdd] is +, which also answers the setup
 * card's first line. [cards] is the suggestion and the buttons under it, given the setup card to place between them.
 */
@Composable
fun TodoRoute(
  viewModel: TodoViewModel,
  onOpen: (Item) -> Unit,
  bottomBar: @Composable () -> Unit = {},
  topNote: @Composable () -> Unit = {},
  menu: (@Composable (Item) -> Unit)? = null,
  onAdd: (() -> Unit)? = null,
  cards: (@Composable (setupCard: @Composable () -> Unit) -> Unit)? = null,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  var newFilter by remember { mutableStateOf(false) }
  ShowsMessagesFromElsewhere(viewModel)

  TodoScreen(
    state = state,
    rows = RowCallbacks(viewModel::toggleDone, viewModel::tapRow, viewModel::longPressRow, menu ?: { ItemMenu(it, viewModel, onEdit = onOpen) }),
    onHideDone = viewModel::setHideDone,
    onUndo = viewModel::undo,
    onAlso = viewModel::runAlso,
    onCloseBar = viewModel::closeBar,
    header = {
      Column {
        topNote()
        val setupCard: @Composable () -> Unit = {
          AppearWith(state.setupLines.takeIf { it.isNotEmpty() }) { lines -> SetupCardView(lines, onLine = { onAdd?.invoke() }, onHide = viewModel::hideSetup) }
        }
        // The suggestion card goes above the setup card and the buttons below it, as on the PC.
        if (cards != null) cards(setupCard) else setupCard()
        FilterRow(state, viewModel, onNewFilter = { newFilter = true })
        SearchBox(state.search, viewModel::setSearch)
      }
    },
    selectionBar = { SelectionBar(state.selection.count, viewModel) },
    bottomBar = bottomBar,
    onAdd = onAdd,
    subLine = if (state.loaded) TodoFigures.subLine(state) else null,
  )
  if (newFilter) NewFilterDialog(viewModel, onDismiss = { newFilter = false })
}

/** While this page is the one showing, the app's messages (from Edit, a suggestion, a sync) land on its bar. */
@Composable
fun ShowsMessagesFromElsewhere(viewModel: TodoViewModel) {
  val shown = LocalPageShown.current
  LaunchedEffect(viewModel, shown) { if (shown) viewModel.showMessagesFromElsewhere() }
}

@Composable
fun TodoScreen(
  state: TodoUiState,
  rows: RowCallbacks,
  onHideDone: (Boolean) -> Unit,
  onUndo: (UiMessage) -> Unit = {},
  onAlso: (UiMessage) -> Unit = {},
  onCloseBar: () -> Unit = {},
  header: @Composable () -> Unit = {},
  selectionBar: @Composable () -> Unit = {},
  bottomBar: @Composable () -> Unit = {},
  onAdd: (() -> Unit)? = null,
  subLine: String? = null,
) {
  val colors = WaypointTheme.colors
  Scaffold(
    topBar = { TodoTopBar(state, onAdd) },
    bottomBar = bottomBar,
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      Appear(state.selection.picking) { selectionBar() }
      // New rows settle into place as they fade in; rows already there, or scrolled to, stay still.
      val arrivals = rememberArrivals(state.groups.flatMap { group -> (group.scheduled + group.todo).flatMap { row -> listOf(row.item.id) + row.shownSteps.map { it.id } } })
      LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag(TodoTags.LIST), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") {
          TitleRow(state, onHideDone)
          AppearWith(subLine) { SubLine(it) }
          Appear(state.quietWeek) { QuietWeekLine() }
          header()
        }
        if (state.isEmpty) item(key = "empty") { Box(calmItem(held = true)) { EmptyLine(state.emptyText) } }
        state.groups.forEach { group -> groupItems(group, state, rows, arrivals) }
      }
      // The Undo bar sits over the capture box and stays until the next change or its ✕, with no timer.
      AppearWith(state.bar) { message ->
        UndoBar(
          message = message.text,
          action = if (message.undo != null) "Undo" else null,
          onAction = { onUndo(message) },
          onClose = onCloseBar,
          second = message.also?.label,
          onSecond = { onAlso(message) },
        )
      }
    }
  }
}

/** To do's counts, from what's on the page. The figures strip itself is on Home. */
object TodoFigures {
  const val LEFT_TODAY = "todo-left-today"

  /** How many open items are due today, under whatever filter or search is showing. */
  fun leftToday(state: TodoUiState): Int = state.groups.sumOf { group -> group.rows.count { !it.item.done && it.item.dueDate == state.today } }

  /** How many open items are due from today through the next 6 days. */
  fun thisWeek(state: TodoUiState): Int =
    state.groups.sumOf { group -> group.rows.count { row -> val due = row.item.dueDate; !row.item.done && due != null && !due.isBefore(state.today) && due.isBefore(state.today.plusDays(7)) } }

  /** The line under the title: "2 left today  ·  9 this week". */
  fun subLine(state: TodoUiState): String = "${leftToday(state)} left today  ·  ${thisWeek(state)} this week"
}

/** The muted line under To do's title, saying what's left. */
@Composable
private fun SubLine(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = WaypointTheme.colors.secondaryText,
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 2.dp, bottom = 6.dp).testTag(TodoFigures.LEFT_TODAY),
  )
}

/** The top of the page, as in the mockup: the square ☰, "To do", then today's date and + to add with details. */
@Composable
private fun TodoTopBar(state: TodoUiState, onAdd: (() -> Unit)?) {
  val colors = WaypointTheme.colors
  TopBarRow(
    name = "To do",
    modifier = Modifier.statusBarsPadding(),
    end = {
      if (state.loaded) {
        Text(TodoPageWords.topDate(state.today), style = MaterialTheme.typography.bodySmall, color = colors.secondaryText, modifier = Modifier.testTag(TodoTags.TOP_DATE))
      }
      if (onAdd != null) SquareButton(onClick = onAdd, icon = R.drawable.ic_add, description = "Add with details", modifier = Modifier.testTag(TodoTags.ADD))
    },
  )
}

/** "To do" (or the filter's name) in the PC's Light title, with the Hide done check box at its end. */
@Composable
private fun TitleRow(state: TodoUiState, onHideDone: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(
      state.title,
      style = MaterialTheme.typography.displaySmall,
      color = WaypointTheme.colors.text,
      modifier = Modifier.weight(1f).semantics { heading() }.testTag(PageTags.TITLE),
    )
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    Row(
      Modifier.heightIn(min = TouchTarget)
        .toggleable(state.hideDone, press, indication = null, role = Role.Checkbox, onValueChange = onHideDone)
        .padding(horizontal = 8.dp)
        .testTag(TodoTags.HIDE_DONE),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TickBox(state.hideDone, pressed = pressed, size = 18.dp)
      Text(ItemGroups.hideDoneLabel(state.doneCount), style = MaterialTheme.typography.labelLarge, color = WaypointTheme.colors.secondaryText)
    }
  }
}

/**
 * The PC's filter column, laid across the phone: All, each calendar with its course groups one step in after it,
 * Personal and the user's own, with their counts, then New filter. Calendars and groups are read-only here: they're
 * named and ordered in Settings -> Schedule.
 */
@Composable
private fun FilterRow(state: TodoUiState, viewModel: TodoViewModel, onNewFilter: () -> Unit) {
  if (state.filters.size <= 1) return
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = PageMargins.Start - 3.dp, end = PageMargins.End, top = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    state.filters.forEach { choice ->
      var menu by remember { mutableStateOf(false) }
      Box {
        Choice(
          text = choice.label,
          picked = !state.waitingOnly && choice.filter?.id == state.filter?.id,
          onClick = { viewModel.pickFilter(choice.filter) },
          onLongClick = if (choice.filter?.source == FilterSource.Custom) ({ menu = true }) else null,
          nested = choice.filter?.nested == true,
          modifier = Modifier.testTag(TodoTags.filter(choice.filter.tagKey())),
        )
        choice.filter?.let { filter -> FilterMenu(menu, onRemove = { viewModel.removeFilter(filter) }, onDismiss = { menu = false }) }
      }
    }
    // The PC's fixed Waiting on entry, after the filters: every wait, due or not.
    if (state.offersWaiting) Choice(state.waitingLabel, picked = state.waitingOnly, onClick = viewModel::pickWaiting, modifier = Modifier.testTag(TodoTags.WAITING))
    Choice(TodoFilters.NEW_FILTER, picked = false, onClick = onNewFilter, quiet = true, modifier = Modifier.testTag(TodoTags.NEW_FILTER))
  }
}

/** How far a course group sits in from its calendar, the phone's one step in. */
internal val NESTED_INDENT = 14.dp

/**
 * The PC's choice: a 1 dp rule frame. Picked, it has the surface fill, an accent frame and SemiBold. A [nested] one, a
 * course group under its calendar, sits one step in, its frame drawn from a short rule that ties it to the calendar.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Choice(
  text: String,
  picked: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  onLongClick: (() -> Unit)? = null,
  quiet: Boolean = false,
  nested: Boolean = false,
) {
  if (nested) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.padding(start = 3.dp).width(NESTED_INDENT - 3.dp).height(1.dp).background(WaypointTheme.colors.rule))
      ChoiceFrame(text, picked, onClick, modifier, onLongClick, quiet, start = 0.dp)
    }
    return
  }
  ChoiceFrame(text, picked, onClick, modifier, onLongClick, quiet, start = 3.dp)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChoiceFrame(text: String, picked: Boolean, onClick: () -> Unit, modifier: Modifier, onLongClick: (() -> Unit)?, quiet: Boolean, start: Dp) {
  val colors = WaypointTheme.colors
  Box(
    modifier
      .minimumInteractiveComponentSize()
      .padding(start = start, end = 3.dp)
      .height(36.dp)
      .background(calmColor(if (picked) colors.surface else colors.background))
      .border(1.dp, calmColor(if (picked) colors.accent else colors.rule))
      .combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = onLongClick?.let { "Filter menu" },
        role = Role.Tab,
        interactionSource = remember { MutableInteractionSource() },
        indication = ripple(color = colors.text),
      )
      .semantics { selected = picked }
      .padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
      color = if (quiet) colors.secondaryText else colors.text,
      maxLines = 1,
    )
  }
}

@Composable
private fun SearchBox(search: String, onSearch: (String) -> Unit) {
  val focus = LocalFocusManager.current
  WaypointField(
    value = search,
    onValueChange = onSearch,
    placeholder = TodoFilters.SEARCH_HINT,
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    trailingIcon =
      if (search.isNotEmpty()) {
        {
          IconButton(onClick = { onSearch("") }, colors = IconButtonDefaults.iconButtonColors(contentColor = WaypointTheme.colors.secondaryText)) {
            Icon(painterResource(R.drawable.ic_dismiss), contentDescription = "Clear search", modifier = Modifier.size(20.dp))
          }
        }
      } else {
        null
      },
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 6.dp).testTag(TodoTags.SEARCH),
  )
}

/** While several rows are being picked: how many, their menu, and through it a way to let go. */
@Composable
private fun SelectionBar(picked: Int, viewModel: TodoViewModel) {
  var menu by remember { mutableStateOf(false) }
  // The last count stays on show while the bar folds away.
  val last = remember { intArrayOf(picked) }
  if (picked > 0) last[0] = picked
  val count = last[0]
  Row(
    Modifier.fillMaxWidth().padding(horizontal = PageMargins.Start, vertical = 4.dp).background(WaypointTheme.colors.surface).border(1.dp, WaypointTheme.colors.rule).testTag(TodoTags.SELECTION_BAR),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(TodoPageWords.selected(count), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 14.dp))
    Box {
      MoreButton(onClick = { menu = true }, description = "More for $count selected", modifier = Modifier.testTag(TodoTags.SELECTION_MENU))
      SeveralMenu(viewModel, menu, onClose = { menu = false })
    }
  }
}

/** The PC's "Getting set up, whenever you like" card: its lines, each a link to where it's done, and Hide this. */
@Composable
private fun SetupCardView(lines: List<SetupLine>, onLine: (SetupLine) -> Unit, onHide: () -> Unit) {
  val colors = WaypointTheme.colors
  TodoCard(Modifier.testTag(TodoTags.SETUP_CARD)) {
    Row(verticalAlignment = Alignment.Top) {
      Column(Modifier.weight(1f).padding(top = 14.dp, bottom = 4.dp)) {
        Text(SetupCard.TITLE, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(bottom = 2.dp))
        lines.forEach { line ->
          Text(
            line.label,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.text,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onLine(line) }.padding(vertical = 12.dp),
          )
        }
      }
      LinkButton(SetupCard.HIDE, onClick = onHide)
    }
  }
}

/** A card above the rows, a style guide panel: the flat surface, square, with a 1 dp rule frame. */
@Composable
fun TodoCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  Box(
    modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 4.dp).background(colors.surface).border(1.dp, colors.rule).padding(start = 14.dp, end = 4.dp)
  ) {
    content()
  }
}

@Composable
private fun EmptyLine(text: String) {
  Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp).testTag(TodoTags.EMPTY), contentAlignment = Alignment.Center) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = WaypointTheme.colors.secondaryText, textAlign = TextAlign.Center)
  }
}

/** One quiet line under the title when the calendars have nothing in the next 7 days. */
@Composable
private fun QuietWeekLine() {
  Text(
    CalendarFollow.NOTHING_AHEAD,
    style = MaterialTheme.typography.bodySmall,
    color = WaypointTheme.colors.secondaryText,
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, bottom = 4.dp).testTag(TodoTags.QUIET_WEEK),
  )
}

/** One line inside a day's panel: a sub-heading, a row or a step, or "2 more after this". */
private sealed interface PanelLine {
  val key: Any

  data class Sub(val label: String, val group: String) : PanelLine {
    override val key get() = "$label-$group"
  }

  data class Row(val item: Item, val step: Boolean) : PanelLine {
    override val key get() = item.id
  }

  data class More(val text: String, val parent: Long) : PanelLine {
    override val key get() = "more-$parent"
  }
}

/**
 * A day: its heading above a panel holding "Scheduled" and its rows, then "To do" and its rows, each sub-heading only
 * when it helps.
 */
private fun LazyListScope.groupItems(group: ItemGroup, state: TodoUiState, rows: RowCallbacks, arrivals: Arrivals<Long>) {
  item(key = "group-${group.label}") { SectionHeading(group.label, calmItem()) }
  val lines = buildList {
    if (group.showsScheduledHeading) add(PanelLine.Sub(TodoPageWords.SCHEDULED, group.label))
    group.scheduled.forEach { addRow(it) }
    if (group.showsTodoHeading) add(PanelLine.Sub(TodoPageWords.TO_DO, group.label))
    group.todo.forEach { addRow(it) }
  }
  lines.forEachIndexed { index, line ->
    val first = index == 0
    item(key = line.key) {
      // Rows fade in and out and slide into place as they're done, added, moved or deleted.
      Box(calmItem().settleIn((line as? PanelLine.Row)?.let { arrivals.isNew(it.item.id) } == true)) {
      when (line) {
        is PanelLine.Sub -> SubHeading(line.label, Modifier.panelRow(first).padding(top = 6.dp, bottom = 2.dp).semantics { heading() })
        is PanelLine.Row -> ItemRowView(line.item, state, rows, step = line.step, first = first)
        is PanelLine.More ->
          Text(
            line.text,
            style = MaterialTheme.typography.bodyMedium,
            color = WaypointTheme.colors.secondaryText,
            modifier = Modifier.fillMaxWidth().panelRow(first).padding(start = StepIndent + 60.dp, top = 4.dp, bottom = 8.dp),
          )
      }
      }
    }
  }
}

private fun MutableList<PanelLine>.addRow(row: ItemRow) {
  add(PanelLine.Row(row.item, step = false))
  row.shownSteps.forEach { add(PanelLine.Row(it, step = true)) }
  row.moreSteps?.let { add(PanelLine.More(it, row.item.id)) }
}

private val StepIndent = 36.dp

/** Whether a row is open and from before today, which gets the red bar as due today does. */
fun isOverdue(item: Item, today: LocalDate): Boolean = !item.done && item.dueDate != null && item.dueDate.isBefore(today)

/**
 * The bar at a row's start: red for due today or overdue, white for an exam in the next 3 days, and none for the
 * rest, done rows included. The style guide keeps colour for things that need attention.
 */
fun markColor(item: Item, state: TodoUiState, colors: WaypointColors): Color? {
  val mark = ItemMarks.of(item, state.today)
  return when {
    item.done || !ItemMarks.standsOut(mark) -> null
    mark == ItemMark.Soon -> colors.soon
    else -> colors.urgent
  }
}

/**
 * The time at a row's end: its start time, or, for an overdue row, the day it was due ("Sat"). The rest of what's
 * known goes on the detail line.
 */
private fun rowWhen(item: Item, today: LocalDate): String? =
  when {
    isOverdue(item, today) -> item.dueDate?.let { date -> if (ChronoUnit.DAYS.between(date, today) < 7) Formats.weekday(date).take(3) else Formats.day(date) }
    else -> item.dueTime?.let { Formats.time(it) }
  }

/** The detail line without the start time, which shows at the row's end: "Event  ·  until 4:00 PM  ·  Every week". */
private fun rowDetail(item: Item, state: TodoUiState): String =
  listOfNotNull(
    item.typeName ?: item.kind.name.takeIf { item.kind != ItemKind.Task && item.kind != ItemKind.Deadline },
    item.endTime?.takeIf { item.dueTime != null }?.let { "until ${Formats.time(it)}" },
    item.recurrence?.label,
    WaitingOn.detail(state.waiting[item.id]),
  ).joinToString("  ·  ")

/**
 * A row in its day's panel, as in the mockup: the bar, the box, the title with its detail line, the time at the end,
 * and the ⋯. Only the box finishes a row. A tap on the words picks the row, with a faint accent fill, and shows a
 * long capture's whole text; a long press picks several. A step is indented under its parent, with no bar and a
 * smaller title. Marked rows have SemiBold titles; done rows are grey and struck through.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRowView(item: Item, state: TodoUiState, rows: RowCallbacks, step: Boolean, first: Boolean) {
  val colors = WaypointTheme.colors
  val selected = item.id in state.selection
  val detail = if (step) "" else rowDetail(item, state)
  val bar = if (step) null else markColor(item, state, colors)
  // The words go grey as the row is done, and come back as it's put back.
  val textColor = calmColor(if (item.done) colors.finished else colors.text)
  val detailColor = calmColor(if (item.done) colors.finished else colors.secondaryText)
  val time = if (step) null else rowWhen(item, state.today)
  val pickFill = calmColor(if (selected) colors.accent.copy(alpha = 0.22f) else colors.accent.copy(alpha = 0f))
  Row(
    Modifier.fillMaxWidth()
      .panelRow(first)
      .height(IntrinsicSize.Min)
      .background(pickFill),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (!step) {
      val meaning = if (item.done) null else ItemMarks.describe(ItemMarks.of(item, state.today))
      RowBar(bar, Modifier.testTag(TodoTags.mark(item.id)).semantics { meaning?.let { contentDescription = it } })
    } else {
      Box(Modifier.width(StepIndent))
    }
    val boxPress = remember { MutableInteractionSource() }
    val boxPressed by boxPress.collectIsPressedAsState()
    Box(
      Modifier.size(if (step) 44.dp else 48.dp)
        .focusRing()
        .toggleable(
          value = item.done,
          interactionSource = boxPress,
          indication = ripple(bounded = false, radius = 22.dp, color = colors.text),
          role = Role.Checkbox,
          onValueChange = { rows.onToggleDone(item) },
        )
        .semantics {
          contentDescription = ItemGroups.spokenName(item, state.today)
          stateDescription = if (item.done) "Done" else "Not done"
        }
        .testTag(TodoTags.checkbox(item.id)),
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done, pressed = boxPressed, size = if (step) 18.dp else 20.dp)
    }
    Column(
      Modifier.weight(1f)
        .animateContentSize(Motion.resize)
        .heightIn(min = if (step) 44.dp else 52.dp)
        .combinedClickable(
          onClick = { rows.onTap(item) },
          onClickLabel = if (selected) "Let go" else "Pick",
          onLongClick = { rows.onLongPress(item) },
          onLongClickLabel = "Pick several",
          interactionSource = remember { MutableInteractionSource() },
          indication = ripple(color = colors.text),
        )
        .semantics { this.selected = selected }
        .padding(start = 2.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
        .testTag(TodoTags.row(item.id)),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        item.title,
        style = MaterialTheme.typography.bodyLarge.let { if (step) it.copy(fontSize = 15.sp) else it },
        fontWeight = if (bar != null) FontWeight.SemiBold else FontWeight.Normal,
        textDecoration = if (item.done) TextDecoration.LineThrough else null,
        color = textColor,
      )
      if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(top = 1.dp))
      if (state.showsFullText(item)) {
        Text(item.body.orEmpty().trim(), style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(top = 4.dp))
      }
    }
    if (time != null) Text(time, style = MaterialTheme.typography.bodyMedium, color = detailColor, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    rows.menu(item)
  }
}
