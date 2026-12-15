package io.github.dl4p1n.waypoint.composeapp.notes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.core.notes.NoteDoc
import io.github.dl4p1n.waypoint.notes.NoteEditorModel
import io.github.dl4p1n.waypoint.notes.NoteRow
import io.github.dl4p1n.waypoint.notes.NoteRows
import io.github.dl4p1n.waypoint.notes.NoteWords
import io.github.dl4p1n.waypoint.notes.NotesBar
import io.github.dl4p1n.waypoint.notes.NotesInFolder
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.notes.NotesState
import io.github.dl4p1n.waypoint.notes.Place
import io.github.dl4p1n.waypoint.notes.ShownFolder

/**
 * Notes on the iPhone, laid out as the Android app's Notes pages: the folder list (All, Unfiled, the folders), a
 * place's notes with a search over them, and a note open to edit with the formatting toolbar above the keyboard. The
 * logic and which page shows are the shared NotesModel; the editor is the shared NoteDoc. The folder list has the
 * page list button at the top left, and the pages over it a back button.
 */
@Composable
fun NotesScreen(model: NotesModel, topBar: @Composable (title: String) -> Unit) {
  val ui by model.state.collectAsState()
  val place by model.place.collectAsState()
  val editor by model.editor.collectAsState()
  val bar by model.bar.collectAsState()
  var sheet by remember { mutableStateOf<NotesSheet?>(null) }
  var problem by remember { mutableStateOf<String?>(null) }
  val colors = WaypointTheme.colors

  // A folder deleted from its own list leaves nothing to show there.
  LaunchedEffect(ui) { model.placeGone(ui) }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    val open = editor
    val shownPlace = place
    when {
      open != null -> NoteEditorPage(open, model, ui, bar)
      shownPlace != null -> NoteListPage(model, ui, shownPlace, bar, onSheet = { sheet = it })
      else -> PlacesPage(model, ui, bar, topBar, onSheet = { sheet = it })
    }

    val close = {
      sheet = null
      problem = null
    }
    val answer: (String?) -> Unit = { found -> if (found == null) close() else problem = found }
    when (val shown = sheet) {
      null -> Unit
      NotesSheet.Add ->
        MenuSheet(
          "Add",
          listOf(
            MenuChoice("Note") {
              close()
              model.newNote()
            },
            MenuChoice("Folder") { sheet = NotesSheet.NewFolder(null) },
          ),
          close,
        )
      is NotesSheet.FolderMenu -> {
        val folder = shown.folder.folder
        MenuSheet(
          folder.name,
          listOf(
            MenuChoice("Rename") { sheet = NotesSheet.RenameFolder(shown.folder) },
            MenuChoice("Move folder into") { sheet = NotesSheet.MoveFolderInto(shown.folder) },
            MenuChoice("New folder inside") { sheet = NotesSheet.NewFolder(folder.id) },
            MenuChoice("Delete folder") {
              close()
              model.deleteFolderOrAsk(folder.id, folder.name) { notes -> sheet = NotesSheet.DeleteFolder(shown.folder, notes) }
            },
          ),
          close,
        )
      }
      is NotesSheet.NoteMenu -> {
        val row = shown.row
        val known = NoteRows.knownFolder(ui, row.folderId)
        MenuSheet(
          row.title,
          listOf(
            if (known != null || ui.folders.isNotEmpty()) {
              MenuChoice("Move to folder") { sheet = NotesSheet.MoveNote(row.id, known) }
            } else {
              MenuChoice("New folder for this note") { sheet = NotesSheet.NewFolderFor(row.id) }
            },
            MenuChoice("Delete note") {
              close()
              model.deleteNote(row.id)
            },
          ),
          close,
        )
      }
      is NotesSheet.NewFolder ->
        NameSheet(
          heading = "New folder",
          hint = if (shown.parentId == null) "Folder name" else "Name of the folder inside",
          confirm = "Add",
          problem = problem,
          onConfirm = { model.newFolder(it, shown.parentId, answer) },
          onClose = close,
        )
      is NotesSheet.NewFolderFor ->
        NameSheet(
          heading = "New folder",
          hint = "Folder name",
          confirm = "Add",
          problem = problem,
          onConfirm = { model.newFolderFor(shown.noteId, it, answer) },
          onClose = close,
        )
      is NotesSheet.RenameFolder ->
        NameSheet(
          heading = "Rename",
          hint = "Folder name",
          confirm = "Rename",
          initial = shown.folder.folder.name,
          problem = problem,
          onConfirm = { model.renameFolder(shown.folder.folder.id, it, answer) },
          onClose = close,
        )
      is NotesSheet.MoveFolderInto ->
        PlacePicker(
          "Move folder into",
          NoteRows.folderDestinations(ui, shown.folder.folder.id),
          onPick = {
            close()
            model.moveFolderInto(shown.folder.folder.id, it.folderId)
          },
          onClose = close,
        )
      is NotesSheet.DeleteFolder -> {
        val folder = shown.folder.folder
        DeleteFolderSheet(
          folder.name,
          shown.notes,
          folder.parentId?.let { ui.folder(it)?.folder?.name },
          onChoice = { choice: NotesInFolder ->
            close()
            model.deleteFolder(folder.id, folder.name, choice)
          },
          onClose = close,
        )
      }
      is NotesSheet.MoveNote ->
        PlacePicker(
          "Move to folder",
          NoteRows.noteDestinations(ui, shown.from),
          onPick = {
            close()
            model.moveNote(shown.noteId, it.folderId, it.name)
          },
          onClose = close,
        )
    }
  }
}

/** The menus and forms over the folder list and a list of notes. */
private sealed interface NotesSheet {
  data object Add : NotesSheet

  data class FolderMenu(val folder: ShownFolder) : NotesSheet

  data class NoteMenu(val row: NoteRow) : NotesSheet

  data class NewFolder(val parentId: Long?) : NotesSheet

  data class NewFolderFor(val noteId: Long) : NotesSheet

  data class RenameFolder(val folder: ShownFolder) : NotesSheet

  data class MoveFolderInto(val folder: ShownFolder) : NotesSheet

  data class DeleteFolder(val folder: ShownFolder, val notes: Int) : NotesSheet

  data class MoveNote(val noteId: Long, val from: Long?) : NotesSheet
}

// The folder list

/** The Notes page: All, Unfiled, then the folders as a tree, as the PC's Notes column. + adds a note or a folder. */
@Composable
private fun PlacesPage(model: NotesModel, ui: NotesState, bar: NotesBar?, topBar: @Composable (String) -> Unit, onSheet: (NotesSheet) -> Unit) {
  Column(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxWidth()) {
      topBar(NoteWords.NOTES)
      Row(Modifier.align(Alignment.TopEnd).height(56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBox("Add", { onSheet(NotesSheet.Add) }) { PlusGlyph() }
      }
    }
    bar?.let { NotesUndoBar(it, model) }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
      item(key = "all") { PlaceRow(NoteWords.ALL, onClick = { model.openPlace(Place.All) }) }
      item(key = "unfiled") { PlaceRow(ui.label(NoteWords.UNFILED, ui.counts[null] ?: 0), onClick = { model.openPlace(Place.Unfiled) }) }
      if (ui.folders.isNotEmpty()) item(key = "rule") { Rule(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
      items(ui.folders, key = { it.folder.id }) { shown ->
        PlaceRow(
          ui.label(shown.folder.name, ui.counts[shown.folder.id] ?: 0),
          onClick = { model.openPlace(Place.Folder(shown.folder.id)) },
          depth = shown.depth,
          more = { MoreButton("More for ${shown.folder.name}") { onSheet(NotesSheet.FolderMenu(shown)) } },
        )
      }
    }
  }
}

/** One place in the folder list: its name and count, indented under the folder it's in, with a ⋯ for folders. */
@Composable
private fun PlaceRow(label: String, onClick: () -> Unit, depth: Int = 0, more: (@Composable () -> Unit)? = null) {
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 48.dp)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(start = PageMargins.Start + (depth * 16).dp, end = if (more != null) 4.dp else PageMargins.End),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.weight(1f).padding(vertical = 8.dp)) { OneLine(label, WaypointTheme.type.bodyLarge) }
    more?.invoke()
  }
}

// A list of notes

/** The notes in one place, newest first, each with its date, folder and first line, and a search over them. */
@Composable
private fun NoteListPage(model: NotesModel, ui: NotesState, place: Place, bar: NotesBar?, onSheet: (NotesSheet) -> Unit) {
  val matches by model.matches.collectAsState()
  val search by model.search.collectAsState()
  val folder = (place as? Place.Folder)?.let { ui.folder(it.id) }
  val rows = remember(ui, place, matches) { model.rows(ui, place, matches) }
  Column(Modifier.fillMaxSize()) {
    SubPageBar(ui.title(place), "Back to Notes", model::back) {
      IconBox("New note", { model.newNote() }) { PlusGlyph() }
      if (folder != null) MoreButton("More for ${folder.folder.name}") { onSheet(NotesSheet.FolderMenu(folder)) }
    }
    bar?.let { NotesUndoBar(it, model) }
    SearchBox(search, model::setSearch)
    if (ui.loaded && rows.isEmpty()) {
      Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), contentAlignment = Alignment.Center) {
        Words(
          when {
            search.isNotBlank() -> NoteWords.NO_MATCHES
            place is Place.Folder -> NoteWords.EMPTY_FOLDER
            else -> NoteWords.EMPTY_PLACE
          },
          WaypointTheme.type.titleSmall,
          color = WaypointTheme.colors.secondaryText,
          align = TextAlign.Center,
        )
      }
    } else {
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(rows, key = { it.id }) { row -> NoteRowItem(row, onOpen = { model.openNote(row.id) }, onMore = { onSheet(NotesSheet.NoteMenu(row)) }) }
      }
    }
  }
}

@Composable
private fun SearchBox(text: String, onChange: (String) -> Unit) {
  val colors = WaypointTheme.colors
  val style = WaypointTheme.type.bodyLarge.copy(color = colors.text)
  BasicTextField(
    value = text,
    onValueChange = onChange,
    singleLine = true,
    textStyle = style,
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    decorationBox = { field ->
      Box(Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 12.dp, vertical = 12.dp)) {
        if (text.isEmpty()) Words(NoteWords.SEARCH_HINT, style, color = colors.secondaryText)
        field()
      }
    },
    modifier =
      Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp, bottom = 8.dp).semantics {
        contentDescription = NoteWords.SEARCH_HINT
      },
  )
}

@Composable
private fun NoteRowItem(row: NoteRow, onOpen: () -> Unit, onMore: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).heightIn(min = 56.dp).padding(start = PageMargins.Start, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
      OneLine(row.title, WaypointTheme.type.bodyLarge)
      OneLine(row.line, WaypointTheme.type.bodyMedium, WaypointTheme.colors.secondaryText)
    }
    MoreButton("More for ${row.title}", onMore)
  }
}

// A note open to edit

private enum class EditorSheet {
  None,
  Menu,
  Move,
  Link,
  Style,
}

/**
 * A note open to edit: its title, the formatted note with the toolbar above the keyboard, and at the top "Saved",
 * Show Markdown, and a menu to move or delete it. Back saves it.
 */
@Composable
private fun NoteEditorPage(editor: NoteEditorModel, model: NotesModel, ui: NotesState, bar: NotesBar?) {
  val colors = WaypointTheme.colors
  val shown by editor.state.collectAsState()
  var sheet by remember(editor) { mutableStateOf(EditorSheet.None) }
  // The editor holds the text; it's made again when the note loads and on Show Markdown.
  val state = remember(editor, shown.load) { if (shown.loaded) EditorState(shown.body, shown.raw, onEdited = editor::changed) else null }
  DisposableEffect(state) {
    if (state != null) editor.attach { state.markdown }
    onDispose {}
  }

  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
      SubPageBar("", "Back to the notes", model::back) {
        if (shown.saved) Words(NoteWords.SAVED, WaypointTheme.type.labelMedium, Modifier.padding(end = 8.dp), color = colors.secondaryText)
        LinkButton(if (shown.raw) NoteWords.SHOW_FORMATTED else NoteWords.SHOW_MARKDOWN, editor::toggleMarkdown)
        MoreButton("More for this note") { sheet = EditorSheet.Menu }
      }
      bar?.let { NotesUndoBar(it, model) }
      if (state != null) {
        MarkdownEditor(
          state,
          modifier = Modifier.weight(1f).fillMaxWidth(),
          onOpenLink = { sheet = EditorSheet.Link },
          header = {
            Column {
              TitleField(shown.title, editor::changeTitle, onNext = { state.command { select(0, 0) } })
              if (shown.gone) {
                Words(NoteWords.NOTE_GONE, WaypointTheme.type.bodyMedium, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, bottom = 8.dp), color = colors.secondaryText)
              }
            }
          },
        )
        NoteToolbar(state, onLink = { sheet = EditorSheet.Link }, onStyle = { sheet = EditorSheet.Style })
      }
    }

    val close = { sheet = EditorSheet.None }
    when (sheet) {
      EditorSheet.None -> Unit
      EditorSheet.Menu ->
        MenuSheet(
          shown.title.ifBlank { "This note" },
          listOf(
            MenuChoice("Move to folder") { sheet = EditorSheet.Move },
            MenuChoice("Delete note") {
              close()
              editor.delete { model.back() }
            },
          ),
          close,
        )
      EditorSheet.Move ->
        PlacePicker(
          "Move to folder",
          NoteRows.noteDestinations(ui, NoteRows.knownFolder(ui, shown.folderId)),
          onPick = {
            close()
            editor.move(it.folderId, it.name)
          },
          onClose = close,
        )
      EditorSheet.Style ->
        MenuSheet(
          "Text style",
          TextStyles.mapIndexed { level, name ->
            MenuChoice(name) {
              close()
              state?.command { setHeading(level) }
            }
          },
          close,
        )
      EditorSheet.Link -> if (state != null) LinkSheet(state, onClose = close)
    }
  }
}

/** Link: the address of the link at the caret, to add, change or (left empty) remove, and Open link for a web one. */
@Composable
private fun LinkSheet(state: EditorState, onClose: () -> Unit) {
  val uri = LocalUriHandler.current
  val current = remember(state) { state.doc.linkAtCaret() }
  NameSheet(
    heading = "Link",
    hint = "A web address. Leave it empty to remove the link.",
    confirm = if (current.isNotEmpty()) "Save" else "Add link",
    initial = current,
    emptyProblem = if (current.isNotEmpty()) null else "Type a web address first.",
    keyboard = KeyboardType.Uri,
    onConfirm = { answer ->
      onClose()
      state.command { setLink(answer) }
    },
    onClose = {
      onClose()
      state.moveCaret()
    },
    extra =
      if (current.isNotEmpty() && NoteDoc.isSafeLink(current)) {
        {
          LinkButton("Open link", {
            onClose()
            runCatching { uri.openUri(current) }
          })
        }
      } else {
        null
      },
  )
}

/** The note's title, above its text, as the PC's Title box. Next on the keyboard goes on to the text. */
@Composable
private fun TitleField(title: String, onChange: (String) -> Unit, onNext: () -> Unit) {
  val colors = WaypointTheme.colors
  val style = WaypointTheme.type.headline.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Normal, color = colors.text)
  BasicTextField(
    value = title,
    onValueChange = onChange,
    textStyle = style,
    singleLine = true,
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    keyboardActions = KeyboardActions(onNext = { onNext() }),
    decorationBox = { field ->
      Box {
        if (title.isEmpty()) Words(NoteWords.TITLE_HINT, style, color = colors.secondaryText)
        field()
      }
    },
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp, bottom = 10.dp).semantics {
      contentDescription = NoteWords.TITLE_HINT
    },
  )
}

// Parts

/** The PC's Undo bar: the surface, what just happened, Undo, and ✕. It stays until the next change or ✕. */
@Composable
private fun NotesUndoBar(bar: NotesBar, model: NotesModel) {
  Row(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).background(WaypointTheme.colors.surface).padding(start = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(bar.text, WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 10.dp))
    if (bar.undo != null) LinkButton(NoteWords.UNDO, model::undo)
    LinkButton("✕", model::closeBar, description = "Close")
  }
}

/** The top of a page over the folder list: back, the title, what can be done here, and a 1 dp rule under it. */
@Composable
private fun SubPageBar(title: String, backLabel: String, onBack: () -> Unit, actions: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
      IconBox(backLabel, onBack, Modifier.padding(start = 4.dp)) { BackGlyph() }
      Box(Modifier.weight(1f).padding(start = 8.dp, end = 8.dp)) { OneLine(title, WaypointTheme.type.titleLarge) }
      Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
    Rule()
  }
}

/** A 48 dp button holding a glyph. */
@Composable
private fun IconBox(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, glyph: @Composable () -> Unit) {
  Box(modifier.size(48.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
    glyph()
  }
}

@Composable
private fun MoreButton(label: String, onClick: () -> Unit) {
  IconBox(label, onClick) { Words("⋯", WaypointTheme.type.titleLarge, color = WaypointTheme.colors.secondaryText) }
}

/** One line of words, cut with … when it doesn't fit. */
@Composable
private fun OneLine(text: String, style: TextStyle, color: Color = WaypointTheme.colors.text) {
  BasicText(text, style = style.copy(color = color), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A plus, the Add button. */
@Composable
private fun PlusGlyph(color: Color = WaypointTheme.colors.text) {
  Canvas(Modifier.size(24.dp)) {
    val stroke = 2.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.5f, w * 0.18f), Offset(w * 0.5f, w * 0.82f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.18f, w * 0.5f), Offset(w * 0.82f, w * 0.5f), stroke, StrokeCap.Square)
  }
}

/** An arrow pointing left, the Back button. */
@Composable
private fun BackGlyph(color: Color = WaypointTheme.colors.text) {
  Canvas(Modifier.size(24.dp)) {
    val stroke = 2.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.2f, w * 0.5f), Offset(w * 0.82f, w * 0.5f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.2f, w * 0.5f), Offset(w * 0.45f, w * 0.25f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.2f, w * 0.5f), Offset(w * 0.45f, w * 0.75f), stroke, StrokeCap.Square)
  }
}
