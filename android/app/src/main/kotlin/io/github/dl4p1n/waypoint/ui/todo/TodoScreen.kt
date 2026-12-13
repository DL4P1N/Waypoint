package io.github.dl4p1n.waypoint.ui.todo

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
import io.github.dl4p1n.waypoint.core.FilterSource
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroup
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemMark
import io.github.dl4p1n.waypoint.core.ItemMarks
import io.github.dl4p1n.waypoint.core.ItemRow
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.core.SetupLine
import io.github.dl4p1n.waypoint.core.TodoFilters
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.ui.common.DoneBox
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.MarkBar
import io.github.dl4p1n.waypoint.ui.common.MoreButton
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
  topEnd: @Composable () -> Unit = {},
  cards: (@Composable (setupCard: @Composable () -> Unit) -> Unit)? = null,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  var newFilter by remember { mutableStateOf(false) }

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
          if (state.setupLines.isNotEmpty()) SetupCardView(state.setupLines, onLine = { onAdd?.invoke() }, onHide = viewModel::hideSetup)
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
    topEnd = topEnd,
  )
  if (newFilter) NewFilterDialog(viewModel, onDismiss = { newFilter = false })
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
  topEnd: @Composable () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  Scaffold(
    topBar = { TodoTopBar(state, onAdd, topEnd) },
    bottomBar = bottomBar,
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      // The PC's Undo bar sits at the top of the page and stays until the next change or its ✕, with no timer.
      state.bar?.let { message ->
        UndoBar(
          message = message.text,
          action = if (message.undo != null) "Undo" else null,
          onAction = { onUndo(message) },
          onClose = onCloseBar,
          second = message.also?.label,
          onSecond = { onAlso(message) },
        )
      }
      if (state.selection.picking) selectionBar()
      LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag(TodoTags.LIST), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") {
          header()
          TitleRow(state, onHideDone)
          if (state.quietWeek) QuietWeekLine()
        }
        if (state.isEmpty) item(key = "empty") { EmptyLine(state.emptyText) }
        state.groups.forEach { group -> groupItems(group, state, rows) }
      }
    }
  }
}

/** The top of the page: the page list button, then today's date as on the PC's top bar, and + to add with details. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoTopBar(state: TodoUiState, onAdd: (() -> Unit)?, topEnd: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  val nav = LocalAppNav.current
  Column {
    TopAppBar(
      title = {
        if (state.loaded) Text(TodoPageWords.topDate(state.today), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag(TodoTags.TOP_DATE))
      },
      navigationIcon = {
        if (nav != null) {
          IconButton(
            onClick = nav::openPageList,
            colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text),
            modifier = Modifier.testTag(PageTags.PAGE_LIST_BUTTON),
          ) {
            Icon(painterResource(R.drawable.ic_menu), contentDescription = "Pages", modifier = Modifier.size(24.dp))
          }
        } else {
          Spacer(Modifier.width(4.dp))
        }
      },
      actions = {
        // The next commitment, after the date as on the PC (gap #42).
        topEnd()
        if (onAdd != null) {
          IconButton(onClick = onAdd, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text), modifier = Modifier.testTag(TodoTags.ADD)) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = "Add with details")
          }
        }
      },
      colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background, scrolledContainerColor = colors.background, titleContentColor = colors.text),
    )
    HorizontalDivider(color = colors.rule)
  }
}

/** "Up next" (or the filter's name) in the PC's Light title, with the Hide done check box at its end. */
@Composable
private fun TitleRow(state: TodoUiState, onHideDone: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = 8.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    PageTitle(state.title, Modifier.weight(1f).testTag(PageTags.TITLE))
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    Row(
      Modifier.heightIn(min = 48.dp)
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
      .background(if (picked) colors.surface else colors.background)
      .border(1.dp, if (picked) colors.accent else colors.rule)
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
private fun SelectionBar(count: Int, viewModel: TodoViewModel) {
  var menu by remember { mutableStateOf(false) }
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).background(WaypointTheme.colors.surface).testTag(TodoTags.SELECTION_BAR),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(TodoPageWords.selected(count), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 16.dp))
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

/** A card above the rows, as on the PC: the surface, square, with a 2 dp accent bar down its start. */
@Composable
fun TodoCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  Row(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 4.dp).height(IntrinsicSize.Min).background(colors.surface)) {
    Box(Modifier.width(2.dp).fillMaxHeight().background(colors.accent))
    Box(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) { content() }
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

/** A day: its heading, then "Scheduled" and its rows, then "To do" and its rows, each sub-heading only when it helps. */
private fun LazyListScope.groupItems(group: ItemGroup, state: TodoUiState, rows: RowCallbacks) {
  item(key = "group-${group.label}") { SectionHeading(group.label) }
  if (group.showsScheduledHeading) item(key = "scheduled-${group.label}") { SubHeading(TodoPageWords.SCHEDULED) }
  group.scheduled.forEach { row -> rowItems(row, state, rows) }
  if (group.showsTodoHeading) item(key = "todo-${group.label}") { SubHeading(TodoPageWords.TO_DO, Modifier.padding(top = 4.dp)) }
  group.todo.forEach { row -> rowItems(row, state, rows) }
}

private val StepIndent = 40.dp

private fun LazyListScope.rowItems(row: ItemRow, state: TodoUiState, rows: RowCallbacks) {
  item(key = row.item.id) { ItemRowView(row.item, state, rows, step = false) }
  row.shownSteps.forEach { step -> item(key = step.id) { ItemRowView(step, state, rows, step = true) } }
  row.moreSteps?.let { more ->
    item(key = "more-${row.item.id}") {
      Text(more, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(start = StepIndent + 64.dp, bottom = 6.dp))
    }
  }
}

/** The mark's colour for a row: what it means, or the finished grey once it's done. */
fun markColor(item: Item, state: TodoUiState, colors: WaypointColors) =
  if (item.done) {
    colors.finished
  } else {
    when (ItemMarks.of(item, state.today)) {
      ItemMark.Urgent -> colors.urgent
      ItemMark.Soon -> colors.soon
      ItemMark.School -> colors.school
      ItemMark.Money -> colors.money
      ItemMark.Personal -> colors.quiet
    }
  }

/**
 * A row as on the PC: the mark, the box, the title with its detail line, and the ⋯. Only the box finishes a row. A tap
 * on the words picks the row, with a faint accent fill, and shows a long capture's whole text; a long press picks
 * several. A step is indented under its parent, with no mark and a smaller title.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRowView(item: Item, state: TodoUiState, rows: RowCallbacks, step: Boolean) {
  val colors = WaypointTheme.colors
  val selected = item.id in state.selection
  val detail = if (step) "" else state.detail(item)
  val textColor = if (item.done) colors.finished else colors.text
  val detailColor = if (item.done) colors.finished else colors.secondaryText
  Row(
    Modifier.fillMaxWidth()
      .padding(start = if (step) StepIndent + 12.dp else 12.dp, end = 4.dp, bottom = 2.dp)
      .height(IntrinsicSize.Min)
      .background(if (selected) colors.accent.copy(alpha = 0.22f) else colors.background, PressShape),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (!step) {
      val meaning = if (item.done) null else ItemMarks.describe(ItemMarks.of(item, state.today))
      MarkBar(
        markColor(item, state, colors),
        Modifier.fillMaxHeight().padding(vertical = 10.dp).testTag(TodoTags.mark(item.id)).semantics { meaning?.let { contentDescription = it } },
      )
    }
    val boxPress = remember { MutableInteractionSource() }
    val boxPressed by boxPress.collectIsPressedAsState()
    Box(
      Modifier.size(if (step) 48.dp else 56.dp)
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
        .heightIn(min = if (step) 44.dp else 56.dp)
        .combinedClickable(
          onClick = { rows.onTap(item) },
          onClickLabel = if (selected) "Let go" else "Pick",
          onLongClick = { rows.onLongPress(item) },
          onLongClickLabel = "Pick several",
          interactionSource = remember { MutableInteractionSource() },
          indication = ripple(color = colors.text),
        )
        .semantics { this.selected = selected }
        .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
        .testTag(TodoTags.row(item.id)),
      verticalArrangement = Arrangement.Center,
    ) {
      Text(
        item.title,
        style = MaterialTheme.typography.bodyLarge.let { if (step) it.copy(fontSize = 15.sp) else it },
        textDecoration = if (item.done) TextDecoration.LineThrough else null,
        color = textColor,
      )
      if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(top = 1.dp))
      if (state.showsFullText(item)) {
        Text(item.body.orEmpty().trim(), style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(top = 4.dp))
      }
    }
    rows.menu(item)
  }
}
