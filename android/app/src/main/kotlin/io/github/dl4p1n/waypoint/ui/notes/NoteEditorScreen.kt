package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.ui.common.Appear
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.notes.NoteDoc
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.ui.common.BackButton
import io.github.dl4p1n.waypoint.ui.common.SmallButton
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import androidx.compose.foundation.layout.statusBarsPadding
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.UndoBarHost
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

object NoteEditorScreenTags {
  const val TITLE = "note-title"
  const val MODE = "note-mode"
  const val MORE = "note-more"
  const val SAVED = "note-saved"
}

private enum class EditorDialog {
  None,
  Move,
  Link,
}

/**
 * A note open to edit: its title, the formatted note with the toolbar above the keyboard, and at the top Show
 * Markdown and a menu to move or delete it. Leaving saves it.
 */
@Composable
fun NoteEditorRoute(viewModel: NoteEditorViewModel, onClose: () -> Unit) {
  val colors = WaypointTheme.colors
  val snackbar = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val editor = viewModel.editor
  val folders by viewModel.folders.collectAsStateWithLifecycle()
  var dialog by remember { mutableStateOf(EditorDialog.None) }
  var menu by remember { mutableStateOf(false) }
  val uri = LocalUriHandler.current

  fun show(message: NoteMessage) {
    scope.launch {
      snackbar.currentSnackbarData?.dismiss()
      val result = snackbar.showSnackbar(message.text, actionLabel = if (message.undo != null) "Undo" else null)
      if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
    }
  }

  Scaffold(
    topBar = {
      val folderName = viewModel.currentFolder?.let { id -> folders.firstOrNull { it.folder.id == id }?.folder?.name }
      TopBarRow(
        folderName ?: "Notes",
        Modifier.statusBarsPadding(),
        quietName = true,
        button = { BackButton("Back to the notes", onBack = onClose) },
        end = {
          Appear(viewModel.saved, fold = false) {
            Text("Saved", style = MaterialTheme.typography.labelMedium, color = colors.quiet, modifier = Modifier.testTag(NoteEditorScreenTags.SAVED))
          }
          SmallButton(if (viewModel.raw) "Show formatted" else "Show Markdown", viewModel::toggleMarkdown, modifier = Modifier.testTag(NoteEditorScreenTags.MODE))
          Box {
            SquareButton(onClick = { menu = true }, icon = R.drawable.ic_more_horiz, description = "More for this note", modifier = Modifier.testTag(NoteEditorScreenTags.MORE))
            WaypointMenu(expanded = menu, onDismissRequest = { menu = false }) {
              WaypointMenuItem(
                "Move to folder",
                {
                  menu = false
                  dialog = EditorDialog.Move
                },
              )
              WaypointMenuDivider()
              WaypointMenuItem(
                "Delete note",
                {
                  menu = false
                  viewModel.delete(onClose)
                },
              )
            }
          }
        },
      )
    },
    snackbarHost = { UndoBarHost(snackbar) },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
      if (editor == null) return@Column
      MarkdownEditor(
        editor,
        modifier = Modifier.weight(1f).fillMaxWidth(),
        onOpenLink = { dialog = EditorDialog.Link },
        header = {
          Column {
            TitleField(viewModel.title, viewModel::changeTitle, onNext = { editor.command { select(0, 0) } })
            val folderName = viewModel.currentFolder?.let { id -> folders.firstOrNull { it.folder.id == id }?.folder?.name } ?: "Unfiled"
            val edited = viewModel.editedAt?.let(Formats::readMoment)?.let { "edited ${Formats.day(it.toLocalDate())}" }
            Text(
              listOfNotNull(folderName, edited).joinToString("  ·  "),
              style = MaterialTheme.typography.titleSmall,
              color = colors.secondaryText,
              modifier = Modifier.padding(start = PageMargins.Start, end = PageMargins.End, bottom = 10.dp),
            )
          }
        },
      )
      NoteToolbar(editor, onLink = { dialog = EditorDialog.Link })
    }
  }

  when (dialog) {
    EditorDialog.None -> Unit
    EditorDialog.Move -> {
      val here = viewModel.currentFolder
      val places = buildList {
        if (here != null) add(Triple(null as Long?, "Unfiled", 0))
        folders.filter { it.folder.id != here }.forEach { add(Triple(it.folder.id, it.folder.name, it.depth)) }
      }
      PlacePicker(
        "Move to folder",
        places.map { it.second to it.third },
        onPick = { index ->
          dialog = EditorDialog.None
          val place = places[index]
          viewModel.move(place.first, place.second, ::show)
        },
        onDismiss = { dialog = EditorDialog.None },
      )
    }
    EditorDialog.Link -> {
      val state = editor ?: return
      val current = remember { state.doc.linkAtCaret() }
      val close = {
        dialog = EditorDialog.None
        state.moveCaret()
      }
      NameDialog(
        heading = "Link",
        hint = "A web address. Leave it empty to remove the link.",
        confirm = if (current.isNotEmpty()) "Save" else "Add link",
        initial = current,
        emptyProblem = if (current.isNotEmpty()) null else "Type a web address first.",
        keyboard = KeyboardType.Uri,
        onConfirm = { answer ->
          dialog = EditorDialog.None
          state.command { setLink(answer) }
        },
        onDismiss = close,
        extra =
          if (current.isNotEmpty() && NoteDoc.isSafeLink(current)) {
            {
              LinkButton("Open link", {
                dialog = EditorDialog.None
                runCatching { uri.openUri(current) }
              })
            }
          } else {
            null
          },
      )
    }
  }
}

/** The note's title, above its text, as the PC's Title box. Enter goes on to the text. */
@Composable
private fun TitleField(title: String, onChange: (String) -> Unit, onNext: () -> Unit) {
  val colors = WaypointTheme.colors
  val style = MaterialTheme.typography.displaySmall.copy(color = colors.text)
  BasicTextField(
    value = title,
    onValueChange = { onChange(it.replace('\n', ' ')) },
    textStyle = style,
    singleLine = true,
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    keyboardActions = KeyboardActions(onNext = { onNext() }),
    decorationBox = { field ->
      Box {
        if (title.isEmpty()) Text("Title", style = style, color = colors.quiet)
        field()
      }
    },
    modifier =
      Modifier.fillMaxWidth()
        .padding(start = PageMargins.Start, end = PageMargins.End, top = 2.dp, bottom = 4.dp)
        .testTag(NoteEditorScreenTags.TITLE),
  )
}
