package io.github.dl4p1n.waypoint.composeapp.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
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
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointColors
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.DoneBox
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.MarkBar
import io.github.dl4p1n.waypoint.composeapp.ui.MenuLine
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.SectionHeading
import io.github.dl4p1n.waypoint.composeapp.ui.SendGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.SubHeading
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.todo.TodoGroup
import io.github.dl4p1n.waypoint.todo.TodoMark
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoState
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.LocalDate

/**
 * To do on the iPhone, laid out as the Android app's To do: today's date at the top, the Undo bar under it, "Up next"
 * with Hide done, the rows by day (Scheduled first), and the capture box at the bottom. A row is its mark, its done
 * box, its title with the detail line, and the ⋯ for Rename and Delete. The logic is the shared TodoModel.
 */
@Composable
fun TodoScreen(model: TodoModel, topBar: @Composable (title: String) -> Unit) {
  val state by model.state.collectAsState()
  var menuFor by remember { mutableStateOf<ItemEntity?>(null) }
  var renaming by remember { mutableStateOf<ItemEntity?>(null) }
  val colors = WaypointTheme.colors

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(state.topDate)
      state.bar?.let { bar -> UndoBar(bar.text, showUndo = bar.undo != null, onUndo = model::undo, onClose = model::closeBar) }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") { TitleRow(state, model::setHideDone) }
        if (state.isEmpty) item(key = "empty") { EmptyLine(TodoWords.EMPTY) }
        state.groups.forEach { group -> groupItems(group, state.today, onToggle = model::toggleDone, onMenu = { menuFor = it }) }
      }
      CaptureBar(onAdd = model::add)
    }

    menuFor?.let { item ->
      RowMenu(
        item,
        onRename = {
          menuFor = null
          renaming = item
        },
        onDelete = {
          menuFor = null
          model.delete(item)
        },
        onClose = { menuFor = null },
      )
    }
    renaming?.let { item ->
      RenameSheet(
        item,
        onSave = {
          model.rename(item, it)
          renaming = null
        },
        onClose = { renaming = null },
      )
    }
  }
}

/** The PC's Undo bar: the surface, what just happened, Undo, and ✕. It stays until the next change or ✕. */
@Composable
private fun UndoBar(text: String, showUndo: Boolean, onUndo: () -> Unit, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).background(colors.surface).padding(start = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(text, WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 10.dp))
    if (showUndo) LinkButton(TodoWords.UNDO, onUndo)
    LinkButton("✕", onClose, description = "Close")
  }
}

/** "Up next" in the PC's Light title, with the Hide done check box at its end. */
@Composable
private fun TitleRow(state: TodoState, onHideDone: (Boolean) -> Unit) {
  val colors = WaypointTheme.colors
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = 8.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Words(TodoWords.UP_NEXT, WaypointTheme.type.headline, Modifier.weight(1f))
    Row(
      Modifier.heightIn(min = 48.dp).toggleable(state.hideDone, role = Role.Checkbox, onValueChange = onHideDone).padding(horizontal = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TickBox(state.hideDone)
      Words(state.hideDoneLabel, WaypointTheme.type.labelLarge, color = colors.secondaryText)
    }
  }
}

@Composable
private fun EmptyLine(text: String) {
  Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), contentAlignment = Alignment.Center) {
    Words(text, WaypointTheme.type.titleSmall, color = WaypointTheme.colors.secondaryText, align = TextAlign.Center)
  }
}

/** A day: its heading, then "Scheduled" and its rows, then "To do" and its rows, each sub-heading only when it helps. */
private fun LazyListScope.groupItems(group: TodoGroup, today: LocalDate?, onToggle: (ItemEntity) -> Unit, onMenu: (ItemEntity) -> Unit) {
  item(key = "group-${group.label}") { SectionHeading(group.label) }
  if (group.showsScheduledHeading) item(key = "scheduled-${group.label}") { SubHeading(TodoWords.SCHEDULED) }
  group.scheduled.forEach { row -> item(key = row.id) { ItemRow(row, today, onToggle, onMenu) } }
  if (group.showsTodoHeading) item(key = "todo-${group.label}") { SubHeading(TodoWords.TO_DO) }
  group.todo.forEach { row -> item(key = row.id) { ItemRow(row, today, onToggle, onMenu) } }
}

private fun markColor(item: ItemEntity, today: LocalDate?, colors: WaypointColors) =
  if (item.done || today == null) {
    colors.finished.takeIf { item.done } ?: colors.quiet
  } else {
    when (TodoRows.mark(item, today)) {
      TodoMark.Urgent -> colors.urgent
      TodoMark.Soon -> colors.soon
      TodoMark.School -> colors.school
      TodoMark.Personal -> colors.quiet
    }
  }

/** A row as on the PC: the mark, the box, the title with its detail line, and the ⋯. Only the box finishes a row. */
@Composable
private fun ItemRow(item: ItemEntity, today: LocalDate?, onToggle: (ItemEntity) -> Unit, onMenu: (ItemEntity) -> Unit) {
  val colors = WaypointTheme.colors
  val detail = TodoRows.rowDetail(item)
  val canTick = TodoRows.canFinishHere(item)
  val textColor = if (item.done) colors.finished else colors.text
  val detailColor = if (item.done) colors.finished else colors.secondaryText
  Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 2.dp).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
    MarkBar(markColor(item, today, colors), Modifier.fillMaxHeight().padding(vertical = 10.dp))
    Box(
      Modifier.size(56.dp)
        .toggleable(value = item.done, enabled = canTick, role = Role.Checkbox, onValueChange = { onToggle(item) })
        .semantics {
          contentDescription = item.title
          stateDescription = if (item.done) "Done" else "Not done"
        },
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done, frame = if (canTick) colors.boxFrame else colors.rule)
    }
    Column(Modifier.weight(1f).heightIn(min = 56.dp).padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.Center) {
      Words(item.title, WaypointTheme.type.bodyLarge, color = textColor, strike = item.done)
      if (detail.isNotEmpty()) Words(detail, WaypointTheme.type.bodyMedium, Modifier.padding(top = 1.dp), color = detailColor)
    }
    Box(
      Modifier.size(48.dp).clickable(role = Role.Button, onClick = { onMenu(item) }).semantics { contentDescription = "More for ${item.title}" },
      contentAlignment = Alignment.Center,
    ) {
      Words("⋯", WaypointTheme.type.titleLarge, color = colors.secondaryText)
    }
  }
}

/**
 * The box at the bottom, as the PC's Ask box: square, the surface fill, a 1 dp accent frame while typing, and the
 * square send button filled with the accent once there's something to add. The keyboard's Send adds it too.
 */
@Composable
private fun CaptureBar(onAdd: (String) -> Boolean) {
  val colors = WaypointTheme.colors
  var field by remember { mutableStateOf(TextFieldValue("")) }
  var focused by remember { mutableStateOf(false) }
  val canSend = field.text.isNotBlank()
  val send = { if (onAdd(field.text)) field = TextFieldValue("") }

  Column(Modifier.fillMaxWidth().background(colors.background)) {
    Rule()
    Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      BasicTextField(
        value = field,
        onValueChange = { field = it },
        maxLines = 4,
        textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        modifier = Modifier.weight(1f).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = "Add to To do" },
        decorationBox = { inner ->
          Box(
            Modifier.fillMaxWidth()
              .heightIn(min = 48.dp)
              .background(colors.surface)
              .border(1.dp, if (focused) colors.accent else colors.surface)
              .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
          ) {
            if (field.text.isEmpty()) Words(TodoWords.CAPTURE_HINT, WaypointTheme.type.bodyLarge, color = colors.secondaryText)
            inner()
          }
        },
      )
      Box(
        Modifier.padding(start = 8.dp)
          .size(48.dp)
          .background(if (canSend) colors.accent else colors.background)
          .border(1.dp, if (canSend) colors.accent else colors.rule)
          .clickable(enabled = canSend, role = Role.Button, onClick = { send() })
          .semantics { contentDescription = "Add" },
        contentAlignment = Alignment.Center,
      ) {
        SendGlyph(if (canSend) colors.onAccent else colors.quiet)
      }
    }
  }
}

/** The row's ⋯: a sheet at the bottom with what can be done to it here. */
@Composable
private fun RowMenu(item: ItemEntity, onRename: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(vertical = 8.dp)) {
      Words(item.title, WaypointTheme.type.bodyMedium, Modifier.padding(horizontal = PageMargins.Start, vertical = 10.dp), color = colors.secondaryText)
      MenuLine("Rename", onRename)
      MenuLine("Delete", onDelete)
      MenuLine("Cancel", onClose)
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** Rename: the title in a box with the keyboard up, Save and Cancel, as Android's rename. */
@Composable
private fun RenameSheet(item: ItemEntity, onSave: (String) -> Unit, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  var field by remember(item.id) { mutableStateOf(TextFieldValue(item.title, TextRange(item.title.length))) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(item.id) { focus.requestFocus() }
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
    Column(
      Modifier.padding(horizontal = 24.dp).fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Words("Rename", WaypointTheme.type.titleLarge)
      BasicTextField(
        value = field,
        onValueChange = { field = it },
        singleLine = true,
        textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSave(field.text) }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Title" },
        decorationBox = { inner ->
          Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(colors.background).border(1.dp, colors.accent).padding(horizontal = 14.dp, vertical = 12.dp)) { inner() }
        },
      )
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        FlatButton("Cancel", onClose)
        FlatButton("Save", { onSave(field.text) }, main = true)
      }
    }
  }
}

/** Keeps a tap on a sheet from reaching the scrim behind it, which closes the sheet. */
@Composable
private fun Modifier.swallowTaps(): Modifier = clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
