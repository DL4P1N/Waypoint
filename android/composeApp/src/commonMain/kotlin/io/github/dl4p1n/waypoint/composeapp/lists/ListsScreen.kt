package io.github.dl4p1n.waypoint.composeapp.lists

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.blockTaps
import io.github.dl4p1n.waypoint.composeapp.ui.scrimCloses
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BackTopBar
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.push
import io.github.dl4p1n.waypoint.composeapp.ui.swap
import io.github.dl4p1n.waypoint.composeapp.ui.CaptureBar
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.MenuLine
import io.github.dl4p1n.waypoint.composeapp.ui.MoreSquare
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.PlusGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.SubLine
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.lists.ListsBar
import io.github.dl4p1n.waypoint.lists.ListsModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long the Undo bar stays, as Android's long snackbar. */
private const val BAR_MILLIS = 10_000L

/**
 * Lists on the iPhone, as the Android app's Lists: the page of lists (Shopping first, then the user's own, each
 * with how much is left), and a list opened over it, which slides in from the right and back out on ←, with the
 * Undo bar at the bottom that both share, so "Removed Packing" stays up for its Undo when the list closes. The
 * logic is the shared ListsModel. The app keeps which list is open ([openId], null for the page of lists), so Home
 * can open one and the bottom bar can step aside for it. [openFirst] opens the list with that name once it's read (a
 * test launch's screenshot).
 */
@Composable
fun ListsScreen(model: ListsModel, topBar: PageBar, openId: Long?, onOpen: (Long?) -> Unit, openFirst: String? = null) {
  val state by model.state.collectAsState()
  var askedFor by remember { mutableStateOf(openFirst) }
  val colors = WaypointTheme.colors

  LaunchedEffect(state.lists, askedFor) {
    val name = askedFor ?: return@LaunchedEffect
    val found = state.lists?.firstOrNull { Lists.same(it.name, name) } ?: return@LaunchedEffect
    onOpen(found.id)
    askedFor = null
  }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    AnimatedContent(
      targetState = openId,
      modifier = Modifier.fillMaxSize(),
      transitionSpec = {
        when {
          initialState == null && targetState != null -> push(forward = true)
          initialState != null && targetState == null -> push(forward = false)
          else -> swap()
        }
      },
      label = "list",
    ) { id ->
      Column(Modifier.fillMaxSize().background(colors.background)) {
        if (id == null) {
          AllLists(model, topBar, onOpen = { onOpen(it) })
        } else {
          OpenList(model, id, onClose = { onOpen(null) })
        }
      }
    }
    // Over an open list, the bar sits above its Add item box.
    Appearing(state.bar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (openId != null) 66.dp else 0.dp)) { bar -> ShownBar(model, bar) }
  }
}

/** The Undo bar: what just happened, Undo, and ✕. It goes after 10 seconds. */
@Composable
private fun ShownBar(model: ListsModel, bar: ListsBar) {
  LaunchedEffect(bar) {
    delay(BAR_MILLIS)
    model.clear(bar)
  }
  UndoBar(bar.text, showUndo = bar.undo != null, onUndo = { model.undo() }, onClose = { model.clear(bar) })
}

/**
 * The Lists page: the Light title with how many lists and things are left, then "Your lists", one panel with
 * Shopping first and the user's own lists, each with how much is left and the first few things on it. A tap opens a
 * list. Hold and drag one of the user's own to move it, or use its ⋯. The + makes a new list.
 */
@Composable
private fun AllLists(model: ListsModel, topBar: PageBar, onOpen: (Long) -> Unit) {
  val state by model.state.collectAsState()
  val scope = rememberCoroutineScope()
  var naming by remember { mutableStateOf(false) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var menuFor by remember { mutableStateOf<String?>(null) }
  val order = rememberDragOrder<String>(onDrop = { model.orderLists(it) })
  val haptics = dragHaptics()

  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
      topBar("Lists") { SquareButton(Lists.NEW_LIST, { naming = true }) { PlusGlyph() } }
      if (state.loaded) {
        val own = state.own
        val shown = order.shown(own.map { it.name })
        val all = listOfNotNull(state.shopping) + own
        val shopping = state.shopping
        val rows = shown.mapNotNull { name -> own.firstOrNull { it.name == name } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
          item(key = "title") { PageTitle("Lists") }
          item(key = "summary") { SubLine(listsSummary(all)) }
          item(key = "heading") { GroupHeading("Your lists") }
          if (shopping != null) item(key = "list-${shopping.id}") { ListRow(shopping, last = rows.isEmpty(), onOpen = { onOpen(shopping.id) }, modifier = calmItem()) }
          itemsIndexed(rows, key = { _, list -> "list-${list.id}" }) { at, list ->
            ListRow(
              list,
              last = at == rows.lastIndex,
              onOpen = { onOpen(list.id) },
              onMenu = { menuFor = list.name },
              dragging = order.dragging == list.name,
              modifier = calmItem(placement = order.dragging != list.name).dragToReorder(order, list.name, haptics),
            )
          }
        }
      }
    }

    menuFor?.let { name ->
      val names = state.own.map { it.name }
      val at = names.indexOf(name)
      Sheet(name, onClose = { menuFor = null }) {
        MenuLine(Lists.RENAME) {
          menuFor = null
          renaming = name
        }
        if (at > 0) {
          MenuLine(Lists.MOVE_UP) {
            menuFor = null
            model.moveList(name, -1)
          }
        }
        if (at in 0 until names.lastIndex) {
          MenuLine(Lists.MOVE_DOWN) {
            menuFor = null
            model.moveList(name, 1)
          }
        }
        MenuLine(Lists.DELETE_LIST) {
          menuFor = null
          model.deleteList(name)
        }
        MenuLine(Lists.CANCEL) { menuFor = null }
      }
    }
    if (naming) {
      NameSheet(
        heading = Lists.NEW_LIST,
        initial = "",
        label = Lists.NEW_LIST_HINT,
        confirm = Lists.ADD,
        onSave = { model.createList(it) },
        onDone = { made ->
          naming = false
          scope.launch { onOpen(model.idOf(made.name)) }
        },
        onClose = { naming = false },
      )
    }
    renaming?.let { name ->
      NameSheet(
        heading = Lists.RENAME,
        initial = name,
        label = Lists.LIST_NAME,
        confirm = Lists.RENAME,
        onSave = { model.renameList(name, it) },
        onDone = { renaming = null },
        onClose = { renaming = null },
      )
    }
  }
}

/** "4 lists  ·  8 things left". */
private fun listsSummary(lists: List<ListOverview>): String {
  val left = lists.sumOf { it.openCount }
  val count = if (lists.size == 1) "1 list" else "${lists.size} lists"
  return "$count  ·  $left ${if (left == 1) "thing" else "things"} left"
}

/** A list in the panel: its name over the first few things on it, how many are left (or "empty"), ›, and its ⋯. */
@Composable
private fun ListRow(list: ListOverview, last: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier, onMenu: (() -> Unit)? = null, dragging: Boolean = false) {
  val colors = WaypointTheme.colors
  val preview = list.entries.filter { !it.done }.take(3).joinToString(", ") { it.text }
  PanelRow(
    last = last,
    modifier = modifier,
    fill = if (dragging) colors.surfaceHover else colors.surface,
    onClick = onOpen,
    onClickLabel = "Open",
    padding = PaddingValues(start = 14.dp, end = if (onMenu != null) 0.dp else 14.dp, top = 10.dp, bottom = 10.dp),
  ) {
    TitleAndDetail(list.name, preview, maxLines = 1)
    if (list.entries.isEmpty()) RowEnd("empty", opens = true, color = colors.quiet) else RowEnd("${list.openCount} left", opens = true)
    if (onMenu != null) RowMore("More for ${list.name}", onMenu)
  }
}

/**
 * One list, as the Android app's open list: "← All lists" with Start over and the list's ⋯, the Light title with how
 * much is left, the open entries ("Left") and the checked ones ("Checked") in their panels, and Add item at the
 * bottom. A box checks an entry off; a tap on its words changes them. Hold and drag an entry
 * to move it, or use its ⋯. Shopping drops what's checked, keeps its name, and keeps the order things were added.
 */
@Composable
private fun OpenList(model: ListsModel, listId: Long, onClose: () -> Unit) {
  val state by model.state.collectAsState()
  val list = state.list(listId)
  var renaming by remember { mutableStateOf(false) }
  var options by remember { mutableStateOf(false) }
  var menuFor by remember { mutableStateOf<ListEntry?>(null) }

  // A list deleted, here or by its Undo elsewhere, closes. Its message stays up on the Lists page.
  LaunchedEffect(state.loaded && list == null) { if (state.loaded && list == null) onClose() }

  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
      ListTopBar(
        onBack = onClose,
        canStartOver = list?.canStartOver == true,
        onStartOver = { list?.let { model.startOver(it.name) } },
        onOptions = if (list != null && !list.isShopping) ({ options = true }) else null,
      )
      if (list != null) {
        Entries(list, model, onMenu = { menuFor = it }, modifier = Modifier.weight(1f))
        CaptureBar(Lists.ADD_ITEM, onAdd = { model.add(list.name, it) }, primary = false, button = Lists.ADD)
      }
    }

    if (options && list != null) {
      Sheet(list.name, onClose = { options = false }) {
        MenuLine(Lists.RENAME) {
          options = false
          renaming = true
        }
        MenuLine(Lists.DELETE_LIST) {
          options = false
          model.deleteList(list.name)
        }
        MenuLine(Lists.CANCEL) { options = false }
      }
    }
    menuFor?.let { entry ->
      if (list != null) {
        val at = list.entries.indexOfFirst { it.id == entry.id }
        val canUp = !list.isShopping && at > 0 && list.entries[at - 1].done == entry.done
        val canDown = !list.isShopping && at in 0 until list.entries.lastIndex && list.entries[at + 1].done == entry.done
        Sheet(entry.text, onClose = { menuFor = null }) {
          if (canUp) {
            MenuLine(Lists.MOVE_UP) {
              menuFor = null
              model.moveEntry(list, entry, -1)
            }
          }
          if (canDown) {
            MenuLine(Lists.MOVE_DOWN) {
              menuFor = null
              model.moveEntry(list, entry, 1)
            }
          }
          MenuLine(Lists.DELETE) {
            menuFor = null
            model.delete(entry)
          }
          MenuLine(Lists.CANCEL) { menuFor = null }
        }
      }
    }
    if (renaming && list != null) {
      NameSheet(
        heading = Lists.RENAME,
        initial = list.name,
        label = Lists.LIST_NAME,
        confirm = Lists.RENAME,
        onSave = { model.renameList(list.name, it) },
        onDone = { renaming = false },
        onClose = { renaming = false },
      )
    }
  }
}

/** An open list's top: "← All lists", then Start over when something's checked, and the list's ⋯. */
@Composable
private fun ListTopBar(onBack: () -> Unit, canStartOver: Boolean, onStartOver: () -> Unit, onOptions: (() -> Unit)?) {
  BackTopBar("All lists", onBack, description = "Back to all lists") {
    if (canStartOver) OutlinedButton(Lists.START_OVER, onStartOver, small = true, description = Lists.START_OVER_TIP)
    if (onOptions != null) MoreSquare(Lists.LIST_OPTIONS, onOptions)
  }
}

@Composable
private fun Entries(list: ListOverview, model: ListsModel, onMenu: (ListEntry) -> Unit, modifier: Modifier = Modifier) {
  var editing by remember(list.id) { mutableStateOf<Long?>(null) }
  val byId = list.entries.associateBy { it.id }
  val order = rememberDragOrder<Long>(onDrop = { model.orderEntries(list.name, it) }, canSwap = { a, b -> byId[a]?.done == byId[b]?.done })
  val shown = order.shown(list.entries.map { it.id }).mapNotNull { byId[it] }
  val haptics = dragHaptics()
  val (open, checked) = shown.partition { !it.done }

  // Each entry keeps its key as it moves between Left and Checked, so checking one off slides it down into place.
  val panel: LazyListScope.(List<ListEntry>) -> Unit = { entries ->
    itemsIndexed(entries, key = { _, entry -> "entry-${entry.id}" }) { at, entry ->
      val held = order.dragging == entry.id
      EntryRow(
        entry,
        last = at == entries.lastIndex,
        editing = editing == entry.id,
        dragging = held,
        onDone = { model.setDone(entry, it) },
        onEdit = { editing = entry.id },
        onEdited = { text ->
          if (editing == entry.id) editing = null
          model.edit(entry, text)
        },
        onMenu = { onMenu(entry) },
        modifier = calmItem(placement = !held).then(if (list.isShopping) Modifier else Modifier.dragToReorder(order, entry.id, haptics)),
      )
    }
  }

  LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 96.dp)) {
    item(key = "title") { PageTitle(list.name) }
    if (list.entries.isNotEmpty()) item(key = "summary") { SubLine("${list.openCount} left of ${list.entries.size}", calmItem()) }
    if (list.entries.isEmpty()) item(key = "empty") { EmptyLine(Lists.emptyText(list.name), calmItem()) }
    if (open.isNotEmpty()) {
      item(key = "left") { Box(calmItem()) { GroupHeading("Left") } }
      panel(open)
    }
    if (checked.isNotEmpty()) {
      item(key = "checked") { Box(calmItem()) { GroupHeading("Checked") } }
      panel(checked)
    }
  }
}

@Composable
private fun EntryRow(
  entry: ListEntry,
  last: Boolean,
  editing: Boolean,
  dragging: Boolean,
  onDone: (Boolean) -> Unit,
  onEdit: () -> Unit,
  onEdited: (String) -> Unit,
  onMenu: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  PanelRow(
    last = last,
    modifier = modifier.animateContentSize(Motion.calm(Motion.MEDIUM)),
    fill = if (dragging) colors.surfaceHover else colors.surface,
    padding = PaddingValues(start = 4.dp),
  ) {
    Box(
      Modifier.size(44.dp)
        .focusOutline()
        .toggleable(entry.done, role = Role.Checkbox, onValueChange = onDone)
        .semantics {
          contentDescription = entry.text
          stateDescription = if (entry.done) "Checked" else "Not checked"
        },
      contentAlignment = Alignment.Center,
    ) {
      TickBox(entry.done)
    }
    if (editing) {
      EditBox(entry.text, onEdited, Modifier.weight(1f))
    } else {
      Words(
        entry.text,
        WaypointTheme.type.bodyLarge,
        Modifier.weight(1f).focusOutline().clickable(onClickLabel = "Change it", role = Role.Button, onClick = onEdit).padding(start = 8.dp, top = 12.dp, bottom = 12.dp),
        color = if (entry.done) colors.quiet else colors.text,
        strike = entry.done,
      )
    }
    RowMore("More for ${entry.text}", onMenu)
  }
}

/** The words of an entry, being changed in place. Done on the keyboard, or leaving the box, saves them. */
@Composable
private fun EditBox(text: String, onEdited: (String) -> Unit, modifier: Modifier = Modifier) {
  var draft by remember { mutableStateOf(TextFieldValue(text, TextRange(0, text.length))) }
  val focus = remember { FocusRequester() }
  var focused by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Input(
    draft,
    { draft = it },
    modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp).focusRequester(focus).onFocusChanged {
      if (focused && !it.isFocused) onEdited(draft.text)
      focused = it.isFocused
    },
    description = draft.text,
    onAction = { onEdited(draft.text) },
  )
}

/**
 * The PC's name form (New list, Rename): a heading, one box, then Cancel and the action. A name that can't be used
 * says why under the box, and the form stays open to fix it.
 */
@Composable
private fun NameSheet(
  heading: String,
  initial: String,
  label: String,
  confirm: String,
  onSave: suspend (String) -> ListEdit,
  onDone: (ListEdit) -> Unit,
  onClose: () -> Unit,
) {
  val colors = WaypointTheme.colors
  var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
  var problem by remember { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  val save: () -> Unit = {
    scope.launch {
      val result = onSave(name.text)
      if (result.problem != null) problem = result.problem else onDone(result)
    }
  }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Box(Modifier.fillMaxSize().background(colors.scrim).scrimCloses(onClose), contentAlignment = Alignment.Center) {
    Column(
      Modifier.padding(horizontal = 24.dp).fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Words(heading, WaypointTheme.type.headline, Modifier.semantics { heading() })
      Words(label, WaypointTheme.type.labelMedium, color = colors.secondaryText)
      Input(
        name,
        {
          name = it
          problem = null
        },
        Modifier.fillMaxWidth().focusRequester(focus),
        description = label,
        problem = problem != null,
        onAction = { save() },
      )
      problem?.let { Words(it, WaypointTheme.type.bodyMedium, color = colors.urgent) }
      Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        FlatButton(Lists.CANCEL, onClose)
        FlatButton(confirm, save, main = true)
      }
    }
  }
}

/** A ⋯ menu: a sheet at the bottom, under the name of what it's for. */
@Composable
private fun Sheet(title: String, onClose: () -> Unit, lines: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).scrimCloses(onClose), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(vertical = 8.dp)) {
      Words(title, WaypointTheme.type.bodyMedium, Modifier.padding(horizontal = PageMargins.Start, vertical = 10.dp).semantics { heading() }, color = colors.secondaryText)
      lines()
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** Keeps a tap on a sheet from reaching the scrim behind it, which closes the sheet. */
@Composable
private fun Modifier.swallowTaps(): Modifier = blockTaps()
