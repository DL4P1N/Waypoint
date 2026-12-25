package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.spots.SavedSpotRow
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.calmColor
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.Route
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.data.NotesInFolder
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.ShownFolder
import io.github.dl4p1n.waypoint.ui.common.EmptyPage
import io.github.dl4p1n.waypoint.ui.common.BackButton
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.PageHeader
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.RowWords
import io.github.dl4p1n.waypoint.ui.common.SectionHeading
import io.github.dl4p1n.waypoint.ui.common.SmallButton
import io.github.dl4p1n.waypoint.ui.common.SquareButton
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import io.github.dl4p1n.waypoint.ui.common.TouchTarget
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.panelRow
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.focus.onFocusChanged
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.PageTopBar
import io.github.dl4p1n.waypoint.ui.common.SubHeading
import io.github.dl4p1n.waypoint.ui.common.UndoBarHost
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A list of notes: all of them, Unfiled, or one folder's. */
@Serializable data class NoteList(val place: Place) : NavKey

/** A note open to edit. An id of 0 starts a new note in [folderId], or Unfiled. */
@Serializable data class NoteEditor(val id: Long = 0, val folderId: Long? = null) : NavKey

/** The spots kept by Save my spot. */
@Serializable data object SavedSpotsList : NavKey

object NotesTags {
  const val ADD = "notes-add"
  const val SEARCH = "notes-search"
  const val ALL = "notes-place-all"
  const val UNFILED = "notes-place-unfiled"
  const val SAVED_SPOTS = "notes-place-saved-spots"

  fun folder(id: Long) = "notes-folder-$id"

  fun note(id: Long) = "notes-note-$id"
}

private fun notesViewModel(app: WaypointApp) = NotesViewModel(NotesData.repository(app), NotesData.bus, NotesData.lists(app))

/** The Notes page: All, Unfiled, the folders, the lists, and Saved spots, as the PC's Notes column. */
@Composable
fun NotesScreen() {
  val app = WaypointApp.of(LocalContext.current)
  val viewModel = viewModel { notesViewModel(app) }
  NotesPlaces(viewModel)
}

/** Screens that open over the Notes page: a list of notes, a note, and Saved spots. */
fun EntryProviderScope<NavKey>.notesEntries() {
  entry<NoteList> { key ->
    val app = WaypointApp.of(LocalContext.current)
    NoteListScreen(viewModel { notesViewModel(app) }, key.place)
  }
  entry<NoteEditor> { key ->
    val app = WaypointApp.of(LocalContext.current)
    val nav = LocalAppNav.current
    val editor = viewModel { NoteEditorViewModel(NotesData.repository(app), NotesData.bus, key.id, key.folderId, app.scope) }
    NoteEditorRoute(editor, onClose = { nav?.back() })
  }
  entry<SavedSpotsList> {
    val app = WaypointApp.of(LocalContext.current)
    SavedSpotsScreen(remember(app) { NotesData.savedSpots(app) })
  }
}

/** Shows the Notes pages' messages on [snackbar], the newest in place of any still showing, with Undo where there is one. */
@Composable
private fun NoteMessages(viewModel: NotesViewModel, snackbar: SnackbarHostState) {
  LaunchedEffect(viewModel) {
    viewModel.messages.collectLatest { message ->
      val result = snackbar.showSnackbar(message.text, actionLabel = if (message.undo != null) "Undo" else null)
      if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
    }
  }
}

/** "12 notes in 3 folders", under the Notes title. */
internal fun notesSummary(ui: NotesUi): String {
  val notes = if (ui.rows.size == 1) "1 note" else "${ui.rows.size} notes"
  val folders = ui.folders.size
  return if (folders == 0) notes else "$notes in ${if (folders == 1) "1 folder" else "$folders folders"}"
}

/**
 * The Notes page, as in the mockup: the Light title and how many notes there are, a search over every note, then
 * "Folders" (All notes, the folders as a tree, Unfiled), the Lists page's lists, and Saved spots, each in its panel.
 */
@Composable
internal fun NotesPlaces(viewModel: NotesViewModel) {
  val colors = WaypointTheme.colors
  val ui by viewModel.state.collectAsStateWithLifecycle()
  val matches by viewModel.matches.collectAsStateWithLifecycle()
  val search by viewModel.search.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  val snackbar = remember { SnackbarHostState() }
  val dialogs = remember { FolderDialogs() }
  var adding by remember { mutableStateOf(false) }
  NoteMessages(viewModel, snackbar)
  Scaffold(
    topBar = {
      TopBarRow(
        "Notes",
        Modifier.statusBarsPadding(),
        end = {
          Box {
            SquareButton(onClick = { adding = true }, icon = R.drawable.ic_add, description = "Add", modifier = Modifier.testTag(NotesTags.ADD))
            WaypointMenu(expanded = adding, onDismissRequest = { adding = false }) {
              WaypointMenuItem(
                "Note",
                {
                  adding = false
                  nav?.open(NoteEditor())
                },
              )
              WaypointMenuItem(
                "Folder",
                {
                  adding = false
                  dialogs.open = FolderDialog.New(null)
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
    val arrivals = rememberArrivals(ui.rows.map { it.id })
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "title") { PageHeader("Notes", sub = if (ui.loaded) notesSummary(ui) else null, titleModifier = Modifier.testTag(PageTags.TITLE)) }
      item(key = "search") { SearchBox(search, { viewModel.search.value = it }) }
      if (search.isNotBlank()) {
        val found = NotesViewModel.rows(ui, Place.All, matches)
        item(key = "found") { SectionHeading("Found", calmItem()) }
        if (found.isEmpty()) {
          item(key = "none") { QuietLine("No notes match that search.", calmItem()) }
        } else {
          itemsIndexed(found, key = { _, row -> row.id }) { at, row ->
            Box(calmItem().settleIn(arrivals.isNew(row.id))) {
              NoteRowItem(row, ui, dialogs, viewModel, first = at == 0, onOpen = { nav?.open(NoteEditor(row.id)) })
            }
          }
        }
        return@LazyColumn
      }
      item(key = "folders") { SectionHeading("Folders", calmItem()) }
      item(key = "all") { PlaceRow("All notes", ui.rows.size, first = true, onClick = { nav?.open(NoteList(Place.All)) }, tag = NotesTags.ALL, modifier = calmItem()) }
      items(ui.folders, key = { it.folder.id }) { shown ->
        PlaceRow(
          shown.folder.name,
          ui.counts[shown.folder.id]?.takeIf { it > 0 },
          onClick = { nav?.open(NoteList(Place.Folder(shown.folder.id))) },
          depth = shown.depth,
          tag = NotesTags.folder(shown.folder.id),
          more = { FolderMenuButton(shown, dialogs, viewModel) },
          modifier = calmItem(),
        )
      }
      item(key = "unfiled") { PlaceRow("Unfiled", ui.counts[null] ?: 0, onClick = { nav?.open(NoteList(Place.Unfiled)) }, quiet = true, tag = NotesTags.UNFILED, modifier = calmItem()) }
      // The Lists page's lists, "Packing  3 left", Shopping first.
      if (ui.lists.isNotEmpty()) {
        item(key = "lists") { SectionHeading("Lists", calmItem()) }
        itemsIndexed(ui.lists, key = { _, list -> "list-" + list.name }) { at, list ->
          PlaceRow(list.name, null, end = if (list.entries == 0) "empty" else "${list.left} left", first = at == 0, onClick = { nav?.goTo(Route.Lists) }, modifier = calmItem())
        }
      }
      item(key = "spots") { SectionHeading("Save my spot", calmItem()) }
      item(key = "saved") { PlaceRow(SavedSpotRow.TITLE, null, first = true, onClick = { nav?.open(SavedSpotsList) }, subtitle = SavedSpotRow.SUBTITLE, tag = NotesTags.SAVED_SPOTS, modifier = calmItem()) }
    }
  }
  FolderDialogsHost(dialogs, viewModel, ui)
}

/** A quiet line where a panel would be, such as an empty search. */
@Composable
private fun QuietLine(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.quiet, modifier = modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 4.dp))
}

/** One place in a panel: its name (indented under the folder it's in), its count and ›, with a ⋯ for folders. */
@Composable
private fun PlaceRow(
  label: String,
  count: Int?,
  onClick: () -> Unit,
  first: Boolean = false,
  depth: Int = 0,
  subtitle: String? = null,
  end: String? = count?.toString(),
  quiet: Boolean = false,
  tag: String? = null,
  more: (@Composable () -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier.fillMaxWidth()
      .panelRow(first)
      .focusRing()
      .heightIn(min = 48.dp)
      .clickable(onClick = onClick)
      .padding(start = 14.dp + (depth * 20).dp, end = if (more != null) 2.dp else 14.dp)
      .let { if (tag != null) it.testTag(tag) else it },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RowWords(label, detail = subtitle, end = end, chevron = true, quietTitle = quiet)
    more?.invoke()
  }
}

// Folder menus and their forms, shared by the folder list and a folder's own list of notes

internal sealed interface FolderDialog {
  data class New(val parentId: Long?) : FolderDialog

  data class Rename(val folder: ShownFolder) : FolderDialog

  data class MoveInto(val folder: ShownFolder) : FolderDialog

  data class Delete(val folder: ShownFolder, val notes: Int) : FolderDialog

  data class NewFor(val noteId: Long) : FolderDialog

  data class MoveNote(val noteId: Long, val from: Long?) : FolderDialog
}

internal class FolderDialogs {
  var open by mutableStateOf<FolderDialog?>(null)
  var problem by mutableStateOf<String?>(null)
}

@Composable
private fun FolderMenuButton(shown: ShownFolder, dialogs: FolderDialogs, viewModel: NotesViewModel, square: Boolean = false) {
  var menu by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val name = shown.folder.name
  Box {
    if (square) SquareButton(onClick = { menu = true }, icon = R.drawable.ic_more_horiz, description = "More for $name") else MoreButton({ menu = true }, "More for $name")
    WaypointMenu(expanded = menu, onDismissRequest = { menu = false }) {
      WaypointMenuItem(
        "Rename",
        {
          menu = false
          dialogs.open = FolderDialog.Rename(shown)
        },
      )
      WaypointMenuItem(
        "Move folder into",
        {
          menu = false
          dialogs.open = FolderDialog.MoveInto(shown)
        },
      )
      WaypointMenuItem(
        "New folder inside",
        {
          menu = false
          dialogs.open = FolderDialog.New(shown.folder.id)
        },
      )
      WaypointMenuDivider()
      WaypointMenuItem(
        "Delete folder",
        {
          menu = false
          scope.launch {
            val notes = viewModel.countNotesIn(shown.folder.id)
            if (notes == 0) viewModel.deleteFolder(shown.folder.id, name, NotesInFolder.Refuse)
            else dialogs.open = FolderDialog.Delete(shown, notes)
          }
        },
      )
    }
  }
}

@Composable
internal fun FolderDialogsHost(dialogs: FolderDialogs, viewModel: NotesViewModel, ui: NotesUi) {
  val open = dialogs.open ?: return
  val close = {
    dialogs.open = null
    dialogs.problem = null
  }
  val result: (String?) -> Unit = { problem -> if (problem == null) close() else dialogs.problem = problem }
  when (open) {
    is FolderDialog.New ->
      NameDialog(
        heading = "New folder",
        hint = if (open.parentId == null) "Folder name" else "Name of the folder inside",
        confirm = "Add",
        problem = dialogs.problem,
        onConfirm = { viewModel.newFolder(it, open.parentId, result) },
        onDismiss = close,
      )
    is FolderDialog.NewFor ->
      NameDialog(
        heading = "New folder",
        hint = "Folder name",
        confirm = "Add",
        problem = dialogs.problem,
        onConfirm = { viewModel.newFolderFor(open.noteId, it, result) },
        onDismiss = close,
      )
    is FolderDialog.Rename ->
      NameDialog(
        heading = "Rename",
        hint = "Folder name",
        confirm = "Rename",
        initial = open.folder.folder.name,
        problem = dialogs.problem,
        onConfirm = { viewModel.renameFolder(open.folder.folder.id, it, result) },
        onDismiss = close,
      )
    is FolderDialog.MoveInto -> {
      val folder = open.folder.folder
      val inside = NotesRepository.inside(ui.folders.map { it.folder }, folder.id)
      val places = buildList {
        if (folder.parentId != null) add(Triple(null as Long?, "Top level", 0))
        ui.folders.filter { it.folder.id !in inside && it.folder.id != folder.parentId }.forEach { add(Triple(it.folder.id, it.folder.name, it.depth)) }
      }
      PlacePicker(
        "Move folder into",
        places.map { it.second to it.third },
        onPick = { index ->
          close()
          viewModel.moveFolderInto(folder.id, places[index].first)
        },
        onDismiss = close,
      )
    }
    is FolderDialog.Delete -> {
      val folder = open.folder.folder
      val parent = folder.parentId?.let { ui.folder(it)?.folder?.name }
      DeleteFolderDialog(
        folder.name,
        open.notes,
        parent,
        onChoice = { choice ->
          close()
          viewModel.deleteFolder(folder.id, folder.name, choice)
        },
        onDismiss = close,
      )
    }
    is FolderDialog.MoveNote -> {
      val places = buildList {
        if (open.from != null) add(Triple(null as Long?, "Unfiled", 0))
        ui.folders.filter { it.folder.id != open.from }.forEach { add(Triple(it.folder.id, it.folder.name, it.depth)) }
      }
      PlacePicker(
        "Move to folder",
        places.map { it.second to it.third },
        onPick = { index ->
          close()
          viewModel.moveNote(open.noteId, places[index].first, places[index].second)
        },
        onDismiss = close,
      )
    }
  }
}

// A list of notes

/** "2 notes", under a list of notes' title. */
private fun countWords(count: Int): String = if (count == 1) "1 note" else "$count notes"

/** The notes in one place, newest first, each with its first line and date, and a search over them. */
@Composable
internal fun NoteListScreen(viewModel: NotesViewModel, place: Place) {
  val colors = WaypointTheme.colors
  val ui by viewModel.state.collectAsStateWithLifecycle()
  val matches by viewModel.matches.collectAsStateWithLifecycle()
  val search by viewModel.search.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  val snackbar = remember { SnackbarHostState() }
  val dialogs = remember { FolderDialogs() }
  NoteMessages(viewModel, snackbar)
  val folder = (place as? Place.Folder)?.let { ui.folder(it.id) }
  val rows = remember(ui, place, matches) { NotesViewModel.rows(ui, place, matches) }
  val all = remember(ui, place) { NotesViewModel.rows(ui, place, null) }
  Scaffold(
    topBar = {
      TopBarRow(
        "Notes",
        Modifier.statusBarsPadding(),
        quietName = true,
        button = { BackButton("Back to Notes") },
        end = {
          SmallButton("New note", onClick = { nav?.open(NoteEditor(folderId = (place as? Place.Folder)?.id)) }, modifier = Modifier.testTag(NotesTags.ADD))
          if (folder != null) FolderMenuButton(folder, dialogs, viewModel, square = true)
        },
      )
    },
    snackbarHost = { UndoBarHost(snackbar) },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    val arrivals = rememberArrivals(all.map { it.id })
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "title") { PageHeader(ui.title(place), sub = if (ui.loaded) countWords(all.size) else null, titleModifier = Modifier.testTag(PageTags.TITLE)) }
      item(key = "search") { SearchBox(search, { viewModel.search.value = it }) }
      if (ui.loaded && rows.isEmpty()) {
        item(key = "empty") {
          QuietLine(
            when {
              search.isNotBlank() -> "No notes match that search."
              place is Place.Folder -> "No notes in this folder yet. Add one with New note."
              else -> "No notes here."
            },
            calmItem(),
          )
        }
      } else {
        item(key = "heading") { SectionHeading(if (search.isNotBlank()) "Found" else "Newest first", calmItem()) }
        itemsIndexed(rows, key = { _, row -> row.id }) { at, row ->
          Box(calmItem().settleIn(arrivals.isNew(row.id))) {
            NoteRowItem(row, ui, dialogs, viewModel, first = at == 0, onOpen = { nav?.open(NoteEditor(row.id)) })
          }
        }
      }
    }
  }
  FolderDialogsHost(dialogs, viewModel, ui)
  // A folder deleted from its own list leaves nothing to show here.
  LaunchedEffect(ui.loaded, folder) { if (ui.loaded && place is Place.Folder && folder == null) nav?.back() }
}

/** The style guide's search input: the surface, a 1 dp #444 frame that turns white while typing, 44 dp tall. */
@Composable
private fun SearchBox(text: String, onChange: (String) -> Unit) {
  val colors = WaypointTheme.colors
  val style = MaterialTheme.typography.bodyLarge.copy(color = colors.text)
  var focused by remember { mutableStateOf(false) }
  BasicTextField(
    value = text,
    onValueChange = onChange,
    singleLine = true,
    textStyle = style,
    cursorBrush = SolidColor(colors.text),
    decorationBox = { field ->
      Box(
        Modifier.fillMaxWidth()
          .heightIn(min = TouchTarget)
          .background(colors.surface)
          .border(if (focused) 2.dp else 1.dp, calmColor(if (focused) colors.text else colors.inputBorder))
          .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
      ) {
        if (text.isEmpty()) Text("Search notes", style = style, color = colors.quiet)
        field()
      }
    },
    modifier =
      Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 14.dp).onFocusChanged { focused = it.isFocused }.testTag(NotesTags.SEARCH),
  )
}

/** A note in its panel, as in the mockup: the title, its folder and first line under it, the date and ›, and its ⋯. */
@Composable
private fun NoteRowItem(row: NoteRow, ui: NotesUi, dialogs: FolderDialogs, viewModel: NotesViewModel, first: Boolean, onOpen: () -> Unit) {
  var menu by remember { mutableStateOf(false) }
  Row(
    Modifier.fillMaxWidth()
      .panelRow(first)
      .focusRing()
      .clickable(onClick = onOpen)
      .heightIn(min = 52.dp)
      .padding(start = 14.dp, end = 2.dp)
      .testTag(NotesTags.note(row.id)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RowWords(row.title, detail = row.detail, end = row.date.ifEmpty { null }, chevron = true)
    Box {
      MoreButton({ menu = true }, "More for ${row.title}")
      WaypointMenu(expanded = menu, onDismissRequest = { menu = false }) {
        val known = row.folderId?.takeIf { id -> ui.folders.any { it.folder.id == id } }
        if (known != null || ui.folders.isNotEmpty()) {
          WaypointMenuItem(
            "Move to folder",
            {
              menu = false
              dialogs.open = FolderDialog.MoveNote(row.id, known)
            },
          )
        } else {
          WaypointMenuItem(
            "New folder for this note",
            {
              menu = false
              dialogs.open = FolderDialog.NewFor(row.id)
            },
          )
        }
        WaypointMenuDivider()
        WaypointMenuItem(
          "Delete note",
          {
            menu = false
            viewModel.deleteNote(row.id)
          },
        )
      }
    }
  }
}

// Saved spots

/** The spots Save my spot keeps, newest first, or the PC's words when there are none. */
@Composable
internal fun SavedSpotsScreen(spots: SavedSpots) {
  val colors = WaypointTheme.colors
  val nav = LocalAppNav.current
  // Null until the first read, so "No saved spots yet" never shows for a moment before the spots come.
  val read by remember(spots) { spots.observe() }.collectAsStateWithLifecycle(null)
  Scaffold(
    topBar = {
      PageTopBar(title = SavedSpotRow.TITLE, navigationIcon = { BackButton("Back to Notes", Modifier.padding(start = PageMargins.Start - 4.dp, end = 4.dp)) })
    },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    val rows = read ?: return@Scaffold
    if (rows.isEmpty()) {
      EmptyPage(padding, SavedSpotRow.EMPTY)
    } else {
      LazyColumn(Modifier.fillMaxSize().padding(padding)) {
        item(key = "heading") { SectionHeading(SavedSpotRow.NEWEST_FIRST, calmItem()) }
        itemsIndexed(rows, key = { _, spot -> spot.id }) { at, spot ->
          Row(calmItem().fillMaxWidth().panelRow(at == 0).heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            RowWords(spot.project, detail = spot.line)
          }
        }
      }
    }
  }
}
