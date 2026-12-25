package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.ui.common.dialogIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.data.NotesInFolder
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object NoteDialogTags {
  const val NAME = "note-dialog-name"
  const val PROBLEM = "note-dialog-problem"
}

/**
 * The PC's small naming form (RenameWindow): a heading, one box, and the main button. A problem shows under the box,
 * read out, and the form stays open so it can be fixed.
 */
@Composable
fun NameDialog(
  heading: String,
  hint: String,
  confirm: String,
  onConfirm: (String) -> Unit,
  onDismiss: () -> Unit,
  initial: String = "",
  problem: String? = null,
  emptyProblem: String? = "Type a name first.",
  keyboard: KeyboardType = KeyboardType.Text,
  extra: (@Composable () -> Unit)? = null,
) {
  var name by remember { mutableStateOf(initial) }
  var shown by remember(problem) { mutableStateOf(problem) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  val submit = {
    if (name.isBlank() && emptyProblem != null) shown = emptyProblem else onConfirm(name.trim())
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    shape = RectangleShape,
    containerColor = WaypointTheme.colors.surface,
    title = { Text(heading, style = MaterialTheme.typography.titleMedium) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = {
            name = it
            shown = null
          },
          label = { Text(hint) },
          singleLine = true,
          shape = RectangleShape,
          keyboardOptions =
            KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, keyboardType = keyboard, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { submit() }),
          modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag(NoteDialogTags.NAME),
        )
        shown?.let {
          Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = WaypointTheme.colors.secondaryText,
            modifier = Modifier.testTag(NoteDialogTags.PROBLEM).semantics { liveRegion = LiveRegionMode.Polite },
          )
        }
        extra?.invoke()
      }
    },
    confirmButton = { ButtonPair(confirm, onConfirm = submit, onDismiss = onDismiss) },
  )
}

/** A choice of places, such as the folders a note can move to, each indented under the folder it's in. */
@Composable
fun PlacePicker(heading: String, places: List<Pair<String, Int>>, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    shape = RectangleShape,
    containerColor = WaypointTheme.colors.surface,
    title = { Text(heading, style = MaterialTheme.typography.titleMedium) },
    text = {
      LazyColumn(Modifier.heightIn(max = 360.dp)) {
        items(places.withIndex().toList()) { (index, place) ->
          TextButton(
            onClick = { onPick(index) },
            shape = RectangleShape,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = (place.second * 16).dp),
          ) {
            Text(place.first, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    },
    confirmButton = { LinkButton("Cancel", onDismiss) },
  )
}

/** The PC's DeleteFolderWindow: where a folder's notes go when it's deleted. Notes are never deleted with it. */
@Composable
fun DeleteFolderDialog(folder: String, notes: Int, parent: String?, onChoice: (NotesInFolder) -> Unit, onDismiss: () -> Unit) {
  val one = notes == 1
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    shape = RectangleShape,
    containerColor = WaypointTheme.colors.surface,
    title = { Text("Delete folder", style = MaterialTheme.typography.titleMedium) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          if (one) "Delete $folder? It has 1 note. Where should it go?" else "Delete $folder? It has $notes notes. Where should they go?",
          style = MaterialTheme.typography.bodyLarge,
        )
        Text(
          "Notes are never deleted with a folder. Folders inside it move up a level.",
          style = MaterialTheme.typography.bodyMedium,
          color = WaypointTheme.colors.secondaryText,
        )
      }
    },
    confirmButton = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        SecondaryButton(if (one) "Move it to Unfiled" else "Move them to Unfiled", { onChoice(NotesInFolder.MoveToUnfiled) }, Modifier.fillMaxWidth())
        if (parent != null) {
          SecondaryButton(if (one) "Move it to $parent" else "Move them to $parent", { onChoice(NotesInFolder.MoveToParent) }, Modifier.fillMaxWidth())
        }
        LinkButton("Cancel", onDismiss, Modifier.semantics { contentDescription = "Cancel" })
      }
    },
  )
}
