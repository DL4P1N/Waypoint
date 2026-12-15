package io.github.dl4p1n.waypoint.composeapp.lists

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.MenuLine
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.Words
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
 * with how much is left), and a list opened over it, with the Undo bar at the bottom that both share, so "Removed
 * Packing" stays up for its Undo when the list closes. The logic is the shared ListsModel. [openFirst] opens the
 * list with that name once it's read (a test launch's screenshot).
 */
@Composable
fun ListsScreen(model: ListsModel, topBar: @Composable (title: String) -> Unit, openFirst: String? = null) {
  val state by model.state.collectAsState()
  var openId by remember { mutableStateOf<Long?>(null) }
  var askedFor by remember { mutableStateOf(openFirst) }
  val colors = WaypointTheme.colors

  LaunchedEffect(state.lists, askedFor) {
    val name = askedFor ?: return@LaunchedEffect
    val found = state.lists?.firstOrNull { Lists.same(it.name, name) } ?: return@LaunchedEffect
    openId = found.id
    askedFor = null
  }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      val id = openId
      if (id == null) {
        AllLists(model, topBar, onOpen = { openId = it })
      } else {
        OpenList(model, id, onClose = { openId = null })
      }
    }
    state.bar?.let { bar -> Box(Modifier.align(Alignment.BottomCenter)) { ShownBar(model, bar) } }
  }
}

/** The Android app's Undo bar: the surface in a 1 dp frame, what just happened, Undo, and ✕. */
@Composable
private fun ShownBar(model: ListsModel, bar: ListsBar) {
  val colors = WaypointTheme.colors
  LaunchedEffect(bar) {
    delay(BAR_MILLIS)
    model.clear(bar)
  }
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).background(colors.surface).border(1.dp, colors.rule).padding(start = 16.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(bar.text, WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 12.dp))
    if (bar.undo != null) LinkButton("Undo", { model.undo() })
    LinkButton("✕", { model.clear(bar) }, description = "Close")
  }
}

/**
 * The Lists page: Shopping first, then the user's own lists with how much is left ("Packing  ·  2 left"). A tap
 * opens a list. Hold and drag one of the user's own to move it, or use its ⋯. The + makes a new list.
 */
@Composable
private fun AllLists(model: ListsModel, topBar: @Composable (String) -> Unit, onOpen: (Long) -> Unit) {
  val state by model.state.collectAsState()
  val scope = rememberCoroutineScope()
  var naming by remember { mutableStateOf(false) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var menuFor by remember { mutableStateOf<String?>(null) }
  val order = rememberDragOrder<String>(onDrop = { model.orderLists(it) })
  val haptics = dragHaptics()

  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
      Box(Modifier.fillMaxWidth()) {
        topBar("Lists")
        Box(
          Modifier.align(Alignment.TopEnd).padding(end = 4.dp, top = 4.dp).size(48.dp)
            .clickable(role = Role.Button, onClick = { naming = true })
            .semantics { contentDescription = Lists.NEW_LIST },
          contentAlignment = Alignment.Center,
        ) {
          PlusGlyph(WaypointTheme.colors.text)
        }
      }
      if (state.loaded) {
        val own = state.own
        val shown = order.shown(own.map { it.name })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 96.dp)) {
          state.shopping?.let { shopping -> ListRow(shopping, onOpen = { onOpen(shopping.id) }) }
          for (name in shown) {
            val list = own.firstOrNull { it.name == name } ?: continue
            ListRow(
              list,
              onOpen = { onOpen(list.id) },
              onMenu = { menuFor = list.name },
              dragging = order.dragging == name,
              modifier = Modifier.dragToReorder(order, name, haptics),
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

@Composable
private fun ListRow(list: ListOverview, onOpen: () -> Unit, modifier: Modifier = Modifier, onMenu: (() -> Unit)? = null, dragging: Boolean = false) {
  val colors = WaypointTheme.colors
  Row(
    modifier
      .fillMaxWidth()
      .background(if (dragging) colors.surface else colors.background)
      .clickable(onClickLabel = "Open", onClick = onOpen)
      .heightIn(min = 52.dp)
      .padding(start = PageMargins.Start, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(Lists.summaryLabel(list.name, list.openCount, list.entries.size), WaypointTheme.type.bodyLarge, Modifier.weight(1f).padding(vertical = 12.dp))
    if (onMenu != null) MoreButton("More for ${list.name}", onMenu) else Spacer(Modifier.size(48.dp))
  }
}

/**
 * One list, as the Android app's open list: Back, the title with Start over and the list's ⋯, the entries, and Add
 * item right under the last one. A box checks an entry off; a tap on its words changes them. Hold and drag an entry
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
        title = list?.name.orEmpty(),
        onBack = onClose,
        canStartOver = list?.canStartOver == true,
        onStartOver = { list?.let { model.startOver(it.name) } },
        onOptions = if (list != null && !list.isShopping) ({ options = true }) else null,
      )
      if (list != null) Entries(list, model, onMenu = { menuFor = it })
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

/** An open list's top: Back, the list's name, then Start over when something's checked, and the list's ⋯. */
@Composable
private fun ListTopBar(title: String, onBack: () -> Unit, canStartOver: Boolean, onStartOver: () -> Unit, onOptions: (() -> Unit)?) {
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack).semantics { contentDescription = "Back" },
        contentAlignment = Alignment.Center,
      ) {
        BackGlyph(colors.text)
      }
      Words(title, WaypointTheme.type.titleLarge, Modifier.padding(start = 8.dp, end = 8.dp).weight(1f))
      if (canStartOver) {
        Box(
          Modifier.heightIn(min = 36.dp)
            .border(1.dp, colors.rule)
            .clickable(role = Role.Button, onClick = onStartOver)
            .semantics { contentDescription = Lists.START_OVER_TIP }
            .padding(horizontal = 12.dp, vertical = 8.dp),
          contentAlignment = Alignment.Center,
        ) {
          Words(Lists.START_OVER, WaypointTheme.type.labelLarge, color = colors.secondaryText)
        }
      }
      if (onOptions != null) MoreButton(Lists.LIST_OPTIONS, onOptions)
    }
    Rule()
  }
}

@Composable
private fun Entries(list: ListOverview, model: ListsModel, onMenu: (ListEntry) -> Unit) {
  val colors = WaypointTheme.colors
  var editing by remember(list.id) { mutableStateOf<Long?>(null) }
  val byId = list.entries.associateBy { it.id }
  val order = rememberDragOrder<Long>(onDrop = { model.orderEntries(list.name, it) }, canSwap = { a, b -> byId[a]?.done == byId[b]?.done })
  val shown = order.shown(list.entries.map { it.id })
  val haptics = dragHaptics()

  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 96.dp)) {
    if (list.entries.isEmpty()) {
      Words(
        Lists.emptyText(list.name),
        WaypointTheme.type.bodyMedium,
        Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 8.dp),
        color = colors.secondaryText,
      )
    }
    for (id in shown) {
      val entry = byId[id] ?: continue
      EntryRow(
        entry,
        editing = editing == entry.id,
        dragging = order.dragging == entry.id,
        onDone = { model.setDone(entry, it) },
        onEdit = { editing = entry.id },
        onEdited = { text ->
          if (editing == entry.id) editing = null
          model.edit(entry, text)
        },
        onMenu = { onMenu(entry) },
        modifier = if (list.isShopping) Modifier else Modifier.dragToReorder(order, entry.id, haptics),
      )
    }
    AddItem(onAdd = { model.add(list.name, it) })
  }
}

@Composable
private fun EntryRow(
  entry: ListEntry,
  editing: Boolean,
  dragging: Boolean,
  onDone: (Boolean) -> Unit,
  onEdit: () -> Unit,
  onEdited: (String) -> Unit,
  onMenu: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  Row(
    modifier.fillMaxWidth().background(if (dragging) colors.surface else colors.background).heightIn(min = 48.dp).padding(start = 6.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      Modifier.size(48.dp)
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
        Modifier.weight(1f).clickable(onClickLabel = "Change it", onClick = onEdit).padding(start = 4.dp, top = 12.dp, bottom = 12.dp),
        color = if (entry.done) colors.secondaryText else colors.text,
        strike = entry.done,
      )
    }
    MoreButton("More for ${entry.text}", onMenu)
  }
}

/** The words of an entry, being changed in place. Done on the keyboard, or leaving the box, saves them. */
@Composable
private fun EditBox(text: String, onEdited: (String) -> Unit, modifier: Modifier = Modifier) {
  var draft by remember { mutableStateOf(TextFieldValue(text, TextRange(0, text.length))) }
  val focus = remember { FocusRequester() }
  var focused by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Field(
    draft,
    { draft = it },
    modifier =
      modifier.padding(start = 4.dp).focusRequester(focus).onFocusChanged {
        if (focused && !it.isFocused) onEdited(draft.text)
        focused = it.isFocused
      },
    framed = true,
    onDone = { onEdited(draft.text) },
  )
}

/** Add item, right under the last entry, so a short list doesn't leave it far below. It stays ready for the next. */
@Composable
private fun AddItem(onAdd: (String) -> Boolean) {
  var field by remember { mutableStateOf(TextFieldValue("")) }
  var focused by remember { mutableStateOf(false) }
  Field(
    field,
    { field = it },
    modifier =
      Modifier.fillMaxWidth()
        .padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp)
        .onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = Lists.ADD_ITEM },
    framed = focused,
    hint = Lists.ADD_ITEM,
    onDone = { if (onAdd(field.text)) field = TextFieldValue("") },
  )
}

/** A one-line box as the PC's: square, the surface fill, and a 1 dp accent frame while typing. */
@Composable
private fun Field(
  value: TextFieldValue,
  onChange: (TextFieldValue) -> Unit,
  modifier: Modifier = Modifier,
  framed: Boolean = false,
  hint: String? = null,
  onDone: () -> Unit,
) {
  val colors = WaypointTheme.colors
  BasicTextField(
    value = value,
    onValueChange = onChange,
    singleLine = true,
    textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
    cursorBrush = SolidColor(colors.accent),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { onDone() }),
    modifier = modifier,
    decorationBox = { inner ->
      Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).background(colors.surface).border(1.dp, if (framed) colors.accent else colors.rule).padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        if (hint != null && value.text.isEmpty()) Words(hint, WaypointTheme.type.bodyLarge, color = colors.secondaryText)
        inner()
      }
    },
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
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
    Column(
      Modifier.padding(horizontal = 24.dp).fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Words(heading, WaypointTheme.type.titleLarge)
      Words(label, WaypointTheme.type.labelMedium, color = colors.secondaryText)
      BasicTextField(
        value = name,
        onValueChange = {
          name = it
          problem = null
        },
        singleLine = true,
        textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { save() }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label },
        decorationBox = { inner ->
          Box(
            Modifier.fillMaxWidth()
              .heightIn(min = 48.dp)
              .background(colors.background)
              .border(1.dp, if (problem != null) colors.urgent else colors.accent)
              .padding(horizontal = 14.dp, vertical = 12.dp)
          ) {
            inner()
          }
        },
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
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(vertical = 8.dp)) {
      Words(title, WaypointTheme.type.bodyMedium, Modifier.padding(horizontal = PageMargins.Start, vertical = 10.dp), color = colors.secondaryText)
      lines()
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** The row's ⋯ in secondary words, one 48 dp target. */
@Composable
private fun MoreButton(description: String, onClick: () -> Unit) {
  Box(Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
    Words("⋯", WaypointTheme.type.titleLarge, color = WaypointTheme.colors.secondaryText, align = TextAlign.Center)
  }
}

/** A plus, New list's button. */
@Composable
private fun PlusGlyph(color: Color) {
  Canvas(Modifier.size(24.dp)) {
    val stroke = 2.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.5f, w * 0.18f), Offset(w * 0.5f, w * 0.82f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.18f, w * 0.5f), Offset(w * 0.82f, w * 0.5f), stroke, StrokeCap.Square)
  }
}

/** An arrow pointing left, Back. */
@Composable
private fun BackGlyph(color: Color) {
  Canvas(Modifier.size(24.dp)) {
    val stroke = 2.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.8f, w * 0.5f), Offset(w * 0.2f, w * 0.5f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.46f, w * 0.24f), Offset(w * 0.2f, w * 0.5f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.46f, w * 0.76f), Offset(w * 0.2f, w * 0.5f), stroke, StrokeCap.Square)
  }
}

/** Keeps a tap on a sheet from reaching the scrim behind it, which closes the sheet. */
@Composable
private fun Modifier.swallowTaps(): Modifier = clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
