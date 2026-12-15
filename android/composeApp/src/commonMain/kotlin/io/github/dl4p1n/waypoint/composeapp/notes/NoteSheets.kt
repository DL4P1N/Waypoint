package io.github.dl4p1n.waypoint.composeapp.notes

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.MenuLine
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.notes.NoteWords
import io.github.dl4p1n.waypoint.notes.NotesInFolder
import io.github.dl4p1n.waypoint.notes.PlaceChoice

/*
 * The Notes pages' menus and forms, drawn as To do's sheets are: a menu slides up from the bottom, and a form sits
 * in the middle over the scrim, square and flat, as the Android app's dialogs (NotesDialogs.kt there).
 */

/** Keeps a tap on a sheet from reaching the scrim behind it, which closes the sheet. */
@Composable
internal fun Modifier.swallowTaps(): Modifier = clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})

/** One line of a menu: its words and what it does. */
internal class MenuChoice(val text: String, val onClick: () -> Unit)

/** A menu at the bottom of the screen, with a heading in secondary words and Cancel at the end. */
@Composable
internal fun MenuSheet(heading: String, choices: List<MenuChoice>, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(vertical = 8.dp)) {
      Words(heading, WaypointTheme.type.bodyMedium, Modifier.padding(horizontal = PageMargins.Start, vertical = 10.dp), color = colors.secondaryText)
      choices.forEach { MenuLine(it.text, it.onClick) }
      MenuLine("Cancel", onClose)
      Spacer(Modifier.height(8.dp))
    }
  }
}

/** A form in the middle of the screen over the scrim: a heading, then its parts. */
@Composable
private fun FormSheet(heading: String, onClose: () -> Unit, content: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  Box(Modifier.fillMaxSize().background(colors.scrim).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
    Column(
      Modifier.padding(horizontal = 24.dp).fillMaxWidth().background(colors.surface).border(1.dp, colors.rule).swallowTaps().padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Words(heading, WaypointTheme.type.titleLarge)
      content()
    }
  }
}

/**
 * The PC's small naming form (RenameWindow): a heading, one box, and the main button. A problem shows under the box,
 * read out, and the form stays open so it can be fixed.
 */
@Composable
internal fun NameSheet(
  heading: String,
  hint: String,
  confirm: String,
  onConfirm: (String) -> Unit,
  onClose: () -> Unit,
  initial: String = "",
  problem: String? = null,
  emptyProblem: String? = "Type a name first.",
  keyboard: KeyboardType = KeyboardType.Text,
  extra: (@Composable () -> Unit)? = null,
) {
  val colors = WaypointTheme.colors
  var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
  var shown by remember(problem) { mutableStateOf(problem) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
  val submit = { if (field.text.isBlank() && emptyProblem != null) shown = emptyProblem else onConfirm(field.text.trim()) }
  FormSheet(heading, onClose) {
    BasicTextField(
      value = field,
      onValueChange = {
        field = it
        shown = null
      },
      singleLine = true,
      textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
      cursorBrush = SolidColor(colors.accent),
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, keyboardType = keyboard, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { submit() }),
      modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = hint },
      decorationBox = { inner ->
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(colors.background).border(1.dp, colors.accent).padding(horizontal = 14.dp, vertical = 12.dp)) {
          if (field.text.isEmpty()) Words(hint, WaypointTheme.type.bodyLarge, color = colors.secondaryText)
          inner()
        }
      },
    )
    shown?.let { Words(it, WaypointTheme.type.bodyMedium, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.secondaryText) }
    extra?.invoke()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      FlatButton("Cancel", onClose)
      FlatButton(confirm, submit, main = true)
    }
  }
}

/** A choice of places, such as the folders a note can move to, each indented under the folder it's in. */
@Composable
internal fun PlacePicker(heading: String, places: List<PlaceChoice>, onPick: (PlaceChoice) -> Unit, onClose: () -> Unit) {
  FormSheet(heading, onClose) {
    LazyColumn(Modifier.heightIn(max = 360.dp)) {
      itemsIndexed(places) { _, place ->
        Box(
          Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = { onPick(place) }).padding(start = (place.depth * 16).dp),
          contentAlignment = Alignment.CenterStart,
        ) {
          Words(place.name, WaypointTheme.type.bodyLarge)
        }
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { LinkButton("Cancel", onClose) }
  }
}

/** The PC's DeleteFolderWindow: where a folder's notes go when it's deleted. Notes are never deleted with it. */
@Composable
internal fun DeleteFolderSheet(folder: String, notes: Int, parent: String?, onChoice: (NotesInFolder) -> Unit, onClose: () -> Unit) {
  FormSheet("Delete folder", onClose) {
    Words(NoteWords.deleteFolderQuestion(folder, notes), WaypointTheme.type.bodyLarge)
    Words(NoteWords.DELETE_FOLDER_NOTE, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
      FlatButton(NoteWords.moveTo(NoteWords.UNFILED, notes), { onChoice(NotesInFolder.MoveToUnfiled) }, Modifier.fillMaxWidth())
      if (parent != null) FlatButton(NoteWords.moveTo(parent, notes), { onChoice(NotesInFolder.MoveToParent) }, Modifier.fillMaxWidth())
      LinkButton("Cancel", onClose, Modifier.fillMaxWidth())
    }
  }
}
