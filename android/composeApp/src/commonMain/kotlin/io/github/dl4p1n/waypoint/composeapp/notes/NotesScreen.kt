package io.github.dl4p1n.waypoint.composeapp.notes

import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BackTopBar
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.push
import io.github.dl4p1n.waypoint.composeapp.ui.swap
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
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
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.core.SmartPunctuation
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.core.notes.NoteDoc
import io.github.dl4p1n.waypoint.core.session.SavedSpots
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
import io.github.dl4p1n.waypoint.spots.SavedSpotRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Notes on the iPhone, laid out as the Android app's Notes pages: the folders page (the search box, then All notes,
 * the folders as a tree and Unfiled in one panel), a place's notes newest first with a search over them, and a note
 * open to edit with the formatting toolbar above the keyboard. The
 * logic and which page shows are the shared NotesModel; the editor is the shared NoteDoc. The folder list has the
 * page's name at the top, and the pages over it a back button; each slides in over the one before. Under the folders
 * is Saved spots, the list of what Save my spot kept ([spots]), only to look back at, as on Android.
 */
@Composable
fun NotesScreen(model: NotesModel, topBar: PageBar, spots: (() -> Flow<List<SavedSpotRow>>)? = null) {
  val ui by model.state.collectAsState()
  val place by model.place.collectAsState()
  val editor by model.editor.collectAsState()
  val bar by model.bar.collectAsState()
  val spotsOpen by model.spotsOpen.collectAsState()
  var sheet by remember { mutableStateOf<NotesSheet?>(null) }
  // Each form has its own, so a late answer to the one before (a second tap on Add) never shows on the next.
  var problem by remember(sheet) { mutableStateOf<String?>(null) }
  val colors = WaypointTheme.colors

  // A folder deleted from its own list leaves nothing to show there.
  LaunchedEffect(ui) { model.placeGone(ui) }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    val open = editor
    val shownPlace = place
    val view =
      when {
        open != null -> NotesView.Editing(open, shownPlace)
        shownPlace != null -> NotesView.InPlace(shownPlace)
        spotsOpen -> NotesView.Spots
        else -> NotesView.Places
      }
    // A deeper page slides in from the right, and back slides it away; the same depth (one note for another) fades.
    AnimatedContent(
      targetState = view,
      modifier = Modifier.fillMaxSize(),
      transitionSpec = {
        when {
          targetState.depth > initialState.depth -> push(forward = true)
          targetState.depth < initialState.depth -> push(forward = false)
          else -> swap()
        }
      },
      label = "notes",
    ) { shown ->
      Box(Modifier.fillMaxSize().background(colors.background)) {
        when (shown) {
          is NotesView.Editing -> NoteEditorPage(shown.editor, model, ui, shown.place, bar)
          is NotesView.InPlace -> NoteListPage(model, ui, shown.place, bar, onSheet = { sheet = it })
          NotesView.Spots -> SavedSpotsPage(model, spots)
          NotesView.Places -> PlacesPage(model, ui, bar, topBar, hasSpots = spots != null, onSheet = { sheet = it })
        }
      }
    }

    val close = { sheet = null }
    val answer: (String?) -> Unit = { found -> if (found == null) close() else problem = found }
    // The menus slide up from the bottom; the forms fade up in the middle. A menu line that opens a form swaps one
    // for the other.
    MenuSheet(
      sheet?.takeIf { it.isMenu },
      heading = { shown ->
        when (shown) {
          is NotesSheet.FolderMenu -> shown.folder.folder.name
          is NotesSheet.NoteMenu -> shown.row.title
          else -> "Add"
        }
      },
      choices = { shown ->
        when (shown) {
          is NotesSheet.FolderMenu -> {
            val folder = shown.folder.folder
            listOf(
              MenuChoice("Rename") { sheet = NotesSheet.RenameFolder(shown.folder) },
              MenuChoice("Move folder into") { sheet = NotesSheet.MoveFolderInto(shown.folder) },
              MenuChoice("New folder inside") { sheet = NotesSheet.NewFolder(folder.id) },
              MenuChoice("Delete folder") {
                close()
                model.deleteFolderOrAsk(folder.id, folder.name) { notes -> sheet = NotesSheet.DeleteFolder(shown.folder, notes) }
              },
            )
          }
          is NotesSheet.NoteMenu -> {
            val row = shown.row
            val known = NoteRows.knownFolder(ui, row.folderId)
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
            )
          }
          else ->
            listOf(
              MenuChoice("Note") {
                close()
                model.newNote()
              },
              MenuChoice("Folder") { sheet = NotesSheet.NewFolder(null) },
            )
        }
      },
      onClose = close,
    )
    FormSheet(sheet?.takeIf { !it.isMenu }, onClose = close) { shown ->
      when (shown) {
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
        NotesSheet.Add,
        is NotesSheet.FolderMenu,
        is NotesSheet.NoteMenu -> Unit
      }
    }
  }
}

/** Which Notes page shows, and how deep it is: the folder list, a place's notes, or a note open to edit. */
private sealed interface NotesView {
  val depth: Int

  data object Places : NotesView {
    override val depth = 0
  }

  data class InPlace(val place: Place) : NotesView {
    override val depth = 1
  }

  data object Spots : NotesView {
    override val depth = 1
  }

  data class Editing(val editor: NoteEditorModel, val place: Place?) : NotesView {
    override val depth = 2
  }
}

/** The menus and forms over the folder list and a list of notes. A menu ([isMenu]) slides up; a form fades up. */
private sealed interface NotesSheet {
  val isMenu: Boolean
    get() = false

  data object Add : NotesSheet {
    override val isMenu = true
  }

  data class FolderMenu(val folder: ShownFolder) : NotesSheet {
    override val isMenu = true
  }

  data class NoteMenu(val row: NoteRow) : NotesSheet {
    override val isMenu = true
  }

  data class NewFolder(val parentId: Long?) : NotesSheet

  data class NewFolderFor(val noteId: Long) : NotesSheet

  data class RenameFolder(val folder: ShownFolder) : NotesSheet

  data class MoveFolderInto(val folder: ShownFolder) : NotesSheet

  data class DeleteFolder(val folder: ShownFolder, val notes: Int) : NotesSheet

  data class MoveNote(val noteId: Long, val from: Long?) : NotesSheet
}

// The folder list

/** "12 notes in 3 folders". */
private fun notesSummary(ui: NotesState): String {
  val notes = if (ui.rows.size == 1) "1 note" else "${ui.rows.size} notes"
  return when (ui.folders.size) {
    0 -> notes
    1 -> "$notes in 1 folder"
    else -> "$notes in ${ui.folders.size} folders"
  }
}

/**
 * The Notes page: the Light title with how many notes and folders there are, the search box (which finds notes in
 * every place and lists them here), then "Folders": All notes, the folders as a tree, and Unfiled, each with its
 * count. + adds a note or a folder; a folder's own page has its ⋯.
 */
@Composable
private fun PlacesPage(model: NotesModel, ui: NotesState, bar: NotesBar?, topBar: PageBar, hasSpots: Boolean, onSheet: (NotesSheet) -> Unit) {
  val matches by model.matches.collectAsState()
  val search by model.search.collectAsState()
  Column(Modifier.fillMaxSize()) {
    topBar(NoteWords.NOTES) { SquareButton("Add", { onSheet(NotesSheet.Add) }) { PlusGlyph() } }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "title") { PageTitle(NoteWords.NOTES) }
      if (ui.loaded) item(key = "summary") { SubLine(notesSummary(ui), calmItem()) }
      item(key = "search") { SearchBox(search, model::setSearch) }
      if (search.isNotBlank()) {
        val found = model.rows(ui, Place.All, matches)
        item(key = "found") { Box(calmItem()) { GroupHeading("Found") } }
        if (found.isEmpty()) {
          item(key = "none") { EmptyLine(NoteWords.NO_MATCHES, calmItem()) }
        } else {
          itemsIndexed(found, key = { _, row -> row.id }) { at, row ->
            NoteRowItem(row, ui, last = at == found.lastIndex, onOpen = { model.openNote(row.id) }, onMore = { onSheet(NotesSheet.NoteMenu(row)) }, calmItem())
          }
        }
      } else {
        item(key = "heading") { Box(calmItem()) { GroupHeading("Folders") } }
        item(key = "all") { PlaceRow(NoteWords.ALL_NOTES, ui.rows.size, last = false, onClick = { model.openPlace(Place.All) }, modifier = calmItem()) }
        items(ui.folders, key = { it.folder.id }) { shown ->
          PlaceRow(
            shown.folder.name,
            ui.counts[shown.folder.id] ?: 0,
            last = false,
            depth = shown.depth,
            onClick = { model.openPlace(Place.Folder(shown.folder.id)) },
            modifier = calmItem(),
          )
        }
        item(key = "unfiled") { PlaceRow(NoteWords.UNFILED, ui.counts[null] ?: 0, last = true, quiet = true, onClick = { model.openPlace(Place.Unfiled) }, modifier = calmItem()) }
        if (hasSpots) {
          item(key = "spots-heading") { Box(calmItem()) { GroupHeading(SavedSpots.TITLE) } }
          item(key = "spots") {
            PanelRow(last = true, modifier = calmItem(), onClick = model::openSpots, onClickLabel = "Open") {
              TitleAndDetail(SavedSpotRow.TITLE, SavedSpotRow.SUBTITLE, maxLines = 1)
              RowEnd(null, opens = true)
            }
          }
        }
      }
    }
    Appearing(bar) { NotesUndoBar(it, model) }
  }
}

/** One place in the Folders panel: its name, indented under the folder it's in, its count and ›. */
@Composable
private fun PlaceRow(name: String, count: Int, last: Boolean, onClick: () -> Unit, depth: Int = 0, quiet: Boolean = false, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  PanelRow(last = last, modifier = modifier, onClick = onClick, padding = PaddingValues(start = 14.dp + (depth * 20).dp, end = 14.dp, top = 10.dp, bottom = 10.dp)) {
    TitleAndDetail(name, null, titleColor = if (quiet) colors.quiet else colors.text, maxLines = 1)
    RowEnd(count.toString(), opens = true)
  }
}

// Saved spots

/** The spots Save my spot kept, newest first, each its project over the day and where it stopped. */
@Composable
private fun SavedSpotsPage(model: NotesModel, spots: (() -> Flow<List<SavedSpotRow>>)?) {
  // Null until the first read, so "No saved spots yet" never shows for a moment before the spots come.
  val read by remember(spots) { spots?.invoke() ?: flowOf(emptyList()) }.collectAsState(null)
  Column(Modifier.fillMaxSize()) {
    BackTopBar(NoteWords.NOTES, model::back, description = "Back to Notes")
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "title") { PageTitle(SavedSpotRow.TITLE) }
      val rows = read ?: return@LazyColumn
      if (rows.isEmpty()) {
        item(key = "empty") { EmptyLine(SavedSpotRow.EMPTY, calmItem()) }
      } else {
        item(key = "heading") { Box(calmItem()) { GroupHeading(SavedSpotRow.NEWEST_FIRST) } }
        itemsIndexed(rows, key = { _, spot -> spot.id }) { at, spot ->
          PanelRow(last = at == rows.lastIndex, modifier = calmItem()) { TitleAndDetail(spot.project, spot.line, Modifier.padding(vertical = 2.dp)) }
        }
      }
    }
  }
}

// A list of notes

/** The notes in one place, newest first, each with its first line and date, and a search over them. */
@Composable
private fun NoteListPage(model: NotesModel, ui: NotesState, place: Place, bar: NotesBar?, onSheet: (NotesSheet) -> Unit) {
  val matches by model.matches.collectAsState()
  val search by model.search.collectAsState()
  val folder = (place as? Place.Folder)?.let { ui.folder(it.id) }
  val rows = remember(ui, place, matches) { model.rows(ui, place, matches) }
  val total = remember(ui, place) { NoteRows.count(ui, place) }
  Column(Modifier.fillMaxSize()) {
    BackTopBar(NoteWords.NOTES, model::back, description = "Back to Notes") {
      OutlinedButton("New note", { model.newNote() }, small = true)
      if (folder != null) MoreSquare("More for ${folder.folder.name}") { onSheet(NotesSheet.FolderMenu(folder)) }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "title") { PageTitle(ui.title(place)) }
      if (ui.loaded) item(key = "summary") { SubLine(if (total == 1) "1 note" else "$total notes", calmItem()) }
      item(key = "search") { SearchBox(search, model::setSearch) }
      if (ui.loaded && rows.isEmpty()) {
        item(key = "empty") {
          EmptyLine(
            when {
              search.isNotBlank() -> NoteWords.NO_MATCHES
              place is Place.Folder -> NoteWords.EMPTY_FOLDER
              else -> NoteWords.EMPTY_PLACE
            },
            calmItem(),
          )
        }
      } else {
        item(key = "heading") { Box(calmItem()) { GroupHeading(if (search.isNotBlank()) "Found" else "Newest first") } }
        itemsIndexed(rows, key = { _, row -> row.id }) { at, row ->
          NoteRowItem(row, ui, last = at == rows.lastIndex, onOpen = { model.openNote(row.id) }, onMore = { onSheet(NotesSheet.NoteMenu(row)) }, calmItem())
        }
      }
    }
    Appearing(bar) { NotesUndoBar(it, model) }
  }
}

@Composable
private fun SearchBox(text: String, onChange: (String) -> Unit) {
  Input(
    text,
    onChange,
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 14.dp),
    hint = NoteWords.SEARCH_HINT,
    imeAction = ImeAction.Search,
    capitalization = KeyboardCapitalization.None,
  )
}

/** A note in its panel: the title over the rest of its line (its folder, its first line), the date and ›, and its ⋯. */
@Composable
private fun NoteRowItem(row: NoteRow, ui: NotesState, last: Boolean, onOpen: () -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
  val date = remember(row, ui) { ui.rows.firstOrNull { it.id == row.id }?.let { data -> runCatching { StoredForms.readMoment(data.createdAt) }.getOrNull() }?.let(NoteRows::day) ?: "" }
  val detail = if (date.isEmpty()) row.line else row.line.removePrefix(date).removePrefix("  ·  ")
  PanelRow(last = last, modifier = modifier, onClick = onOpen, onClickLabel = "Open", padding = PaddingValues(start = 14.dp, top = 10.dp, bottom = 10.dp)) {
    TitleAndDetail(row.title, detail, maxLines = 1)
    RowEnd(date, opens = true)
    RowMore("More for ${row.title}", onMore)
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
private fun NoteEditorPage(editor: NoteEditorModel, model: NotesModel, ui: NotesState, place: Place?, bar: NotesBar?) {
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
      BackTopBar(place?.let(ui::title) ?: NoteWords.NOTES, model::back, description = "Back to the notes") {
        Reveal(shown.saved, sideways = true) { Words(NoteWords.SAVED, WaypointTheme.type.labelMedium, color = colors.quiet) }
        OutlinedButton(if (shown.raw) NoteWords.SHOW_FORMATTED else NoteWords.SHOW_MARKDOWN, editor::toggleMarkdown, small = true)
        MoreSquare("More for this note") { sheet = EditorSheet.Menu }
      }
      if (state != null) {
        MarkdownEditor(
          state,
          modifier = Modifier.weight(1f).fillMaxWidth(),
          onOpenLink = { sheet = EditorSheet.Link },
          header = {
            Column {
              TitleField(shown.title, editor::changeTitle, onNext = { state.command { select(0, 0) } })
              SubLine(NoteRows.knownFolder(ui, shown.folderId)?.let { ui.folder(it)?.folder?.name } ?: NoteWords.UNFILED, Modifier.padding(bottom = 14.dp))
              Reveal(shown.gone) {
                Words(NoteWords.NOTE_GONE, WaypointTheme.type.bodyMedium, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, bottom = 8.dp), color = colors.secondaryText)
              }
            }
          },
        )
        Appearing(bar) { NotesUndoBar(it, model) }
        NoteToolbar(state, onLink = { sheet = EditorSheet.Link }, onStyle = { sheet = EditorSheet.Style })
      }
    }

    val close = { sheet = EditorSheet.None }
    // The menu and Text style slide up from the bottom; Move to folder and Link fade up in the middle.
    MenuSheet(
      sheet.takeIf { it == EditorSheet.Menu || it == EditorSheet.Style },
      heading = { if (it == EditorSheet.Style) "Text style" else shown.title.ifBlank { "This note" } },
      choices = { asked ->
        if (asked == EditorSheet.Style) {
          TextStyles.mapIndexed { level, name ->
            MenuChoice(name) {
              close()
              state?.command { setHeading(level) }
            }
          }
        } else {
          listOf(
            MenuChoice("Move to folder") { sheet = EditorSheet.Move },
            MenuChoice("Delete note") {
              close()
              editor.delete { model.back() }
            },
          )
        }
      },
      onClose = close,
    )
    // Closing Link by a tap beside it puts the caret back where it was, as its Cancel does.
    val closeForm = {
      if (sheet == EditorSheet.Link) state?.moveCaret()
      close()
    }
    FormSheet(sheet.takeIf { it == EditorSheet.Move || (it == EditorSheet.Link && state != null) }, onClose = closeForm) { asked ->
      if (asked == EditorSheet.Move) {
        PlacePicker(
          "Move to folder",
          NoteRows.noteDestinations(ui, NoteRows.knownFolder(ui, shown.folderId)),
          onPick = {
            close()
            editor.move(it.folderId, it.name)
          },
          onClose = close,
        )
      } else if (state != null) {
        LinkSheet(state, onClose = close)
      }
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
  val style = WaypointTheme.type.pageTitle.copy(color = colors.text)
  BasicTextField(
    value = title,
    onValueChange = { typed -> onChange(SmartPunctuation.straightQuotes(typed)) },
    textStyle = style,
    singleLine = true,
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
    keyboardActions = KeyboardActions(onNext = { onNext() }),
    decorationBox = { field ->
      Box {
        if (title.isEmpty()) Words(NoteWords.TITLE_HINT, style, color = colors.quiet)
        field()
      }
    },
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 2.dp).focusOutline().semantics {
      contentDescription = NoteWords.TITLE_HINT
    },
  )
}

// Parts

/** The Undo bar: what just happened, Undo, and ✕. It stays until the next change or ✕. */
@Composable
private fun NotesUndoBar(bar: NotesBar, model: NotesModel) {
  UndoBar(bar.text, showUndo = bar.undo != null, onUndo = model::undo, onClose = model::closeBar, undoLabel = NoteWords.UNDO)
}
