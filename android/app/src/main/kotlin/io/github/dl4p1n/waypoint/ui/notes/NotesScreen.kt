package io.github.dl4p1n.waypoint.ui.notes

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

private fun notesViewModel(app: WaypointApp) = NotesViewModel(NotesData.repository(app), NotesData.bus, NotesData.lists)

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
  entry<SavedSpotsList> { SavedSpotsScreen() }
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

@Composable
internal fun NotesPlaces(viewModel: NotesViewModel) {
  val colors = WaypointTheme.colors
  val ui by viewModel.state.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  val snackbar = remember { SnackbarHostState() }
  val dialogs = remember { FolderDialogs() }
  var adding by remember { mutableStateOf(false) }
  NoteMessages(viewModel, snackbar)
  PageScaffold(
    title = "Notes",
    snackbarHost = snackbar,
    actions = {
      Box {
        IconButton(onClick = { adding = true }, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text), modifier = Modifier.testTag(NotesTags.ADD)) {
          Icon(painterResource(R.drawable.ic_add), contentDescription = "Add", modifier = Modifier.size(24.dp))
        }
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
  ) { padding ->
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(vertical = 8.dp)) {
      item { PlaceRow("All", onClick = { nav?.open(NoteList(Place.All)) }, tag = NotesTags.ALL) }
      item {
        PlaceRow(ui.label("Unfiled", ui.counts[null] ?: 0), onClick = { nav?.open(NoteList(Place.Unfiled)) }, tag = NotesTags.UNFILED)
      }
      if (ui.folders.isNotEmpty()) item { Rule() }
      items(ui.folders, key = { it.folder.id }) { shown ->
        PlaceRow(
          ui.label(shown.folder.name, ui.counts[shown.folder.id] ?: 0),
          onClick = { nav?.open(NoteList(Place.Folder(shown.folder.id))) },
          depth = shown.depth,
          tag = NotesTags.folder(shown.folder.id),
          more = { FolderMenuButton(shown, dialogs, viewModel) },
        )
      }
      // LISTS: rows from the Lists page's summaries ("Packing  ·  2 left") go here once NotesData.lists is set.
      if (ui.lists.isNotEmpty()) {
        item { Rule() }
        item { SubHeading("Lists", Modifier.padding(start = PageMargins.Start, top = 8.dp, bottom = 4.dp)) }
        items(ui.lists, key = { "list-" + it.name }) { list -> PlaceRow(list.label, onClick = { nav?.goTo(Route.Lists) }) }
      }
      item { Rule() }
      item { PlaceRow("Saved spots", onClick = { nav?.open(SavedSpotsList) }, subtitle = "From Save my spot", tag = NotesTags.SAVED_SPOTS) }
    }
  }
  FolderDialogsHost(dialogs, viewModel, ui)
}

@Composable
private fun Rule() {
  HorizontalDivider(color = WaypointTheme.colors.rule, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
}

/** One place in the folder list: its name and count, indented under the folder it's in, with a ⋯ for folders. */
@Composable
private fun PlaceRow(
  label: String,
  onClick: () -> Unit,
  depth: Int = 0,
  subtitle: String? = null,
  tag: String? = null,
  more: (@Composable () -> Unit)? = null,
) {
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 48.dp)
      .clickable(onClick = onClick)
      .padding(start = PageMargins.Start + (depth * 16).dp, end = if (more != null) 4.dp else PageMargins.End)
      .let { if (tag != null) it.testTag(tag) else it },
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = WaypointTheme.colors.secondaryText)
    }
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
private fun FolderMenuButton(shown: ShownFolder, dialogs: FolderDialogs, viewModel: NotesViewModel) {
  var menu by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val name = shown.folder.name
  Box {
    MoreButton({ menu = true }, "More for $name")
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

/** The notes in one place, newest first, each with its date, folder and first line, and a search over them. */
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
  Scaffold(
    topBar = {
      PageTopBar(
        title = ui.title(place),
        navigationIcon = {
          IconButton(onClick = { nav?.back() }, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text)) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = "Back to Notes", modifier = Modifier.size(24.dp))
          }
        },
        actions = {
          IconButton(
            onClick = { nav?.open(NoteEditor(folderId = (place as? Place.Folder)?.id)) },
            colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text),
            modifier = Modifier.testTag(NotesTags.ADD),
          ) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = "New note", modifier = Modifier.size(24.dp))
          }
          if (folder != null) FolderMenuButton(folder, dialogs, viewModel)
        },
      )
    },
    snackbarHost = { UndoBarHost(snackbar) },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      SearchBox(search, { viewModel.search.value = it })
      if (ui.loaded && rows.isEmpty()) {
        EmptyPage(
          PaddingValues(0.dp),
          when {
            search.isNotBlank() -> "No notes match that search."
            place is Place.Folder -> "No notes in this folder yet. Add one with +."
            else -> "No notes here."
          },
        )
      } else {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
          items(rows, key = { it.id }) { row ->
            NoteRowItem(row, ui, dialogs, viewModel, onOpen = { nav?.open(NoteEditor(row.id)) })
          }
        }
      }
    }
  }
  FolderDialogsHost(dialogs, viewModel, ui)
  // A folder deleted from its own list leaves nothing to show here.
  LaunchedEffect(ui.loaded, folder) { if (ui.loaded && place is Place.Folder && folder == null) nav?.back() }
}

@Composable
private fun SearchBox(text: String, onChange: (String) -> Unit) {
  val colors = WaypointTheme.colors
  val style = MaterialTheme.typography.bodyLarge.copy(color = colors.text)
  BasicTextField(
    value = text,
    onValueChange = onChange,
    singleLine = true,
    textStyle = style,
    cursorBrush = SolidColor(colors.text),
    decorationBox = { field ->
      Box(Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 12.dp, vertical = 12.dp)) {
        if (text.isEmpty()) Text("Search notes", style = style, color = colors.secondaryText)
        field()
      }
    },
    modifier = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp, bottom = 8.dp).testTag(NotesTags.SEARCH),
  )
}

@Composable
private fun NoteRowItem(row: NoteRow, ui: NotesUi, dialogs: FolderDialogs, viewModel: NotesViewModel, onOpen: () -> Unit) {
  val colors = WaypointTheme.colors
  var menu by remember { mutableStateOf(false) }
  Row(
    Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 56.dp).padding(start = PageMargins.Start, end = 4.dp).testTag(NotesTags.note(row.id)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
      Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(row.line, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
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

/**
 * SAVED SPOTS: the spots Save my spot keeps, newest first. The reminder cards agent's saved_spots table fills
 * [NotesData.savedSpots]; until then the page says there are none, in the PC's words.
 */
@Composable
internal fun SavedSpotsScreen(spots: SavedSpots = NotesData.savedSpots) {
  val colors = WaypointTheme.colors
  val nav = LocalAppNav.current
  val rows by remember(spots) { spots.observe() }.collectAsStateWithLifecycle(emptyList())
  Scaffold(
    topBar = {
      PageTopBar(
        title = "Saved spots",
        navigationIcon = {
          IconButton(onClick = { nav?.back() }, colors = IconButtonDefaults.iconButtonColors(contentColor = colors.text)) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = "Back to Notes", modifier = Modifier.size(24.dp))
          }
        },
      )
    },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    if (rows.isEmpty()) {
      EmptyPage(padding, "No saved spots yet. Save my spot keeps one.")
    } else {
      LazyColumn(Modifier.fillMaxSize().padding(padding)) {
        items(rows, key = { it.id }) { spot ->
          Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = PageMargins.Start, vertical = 8.dp)) {
            Text(spot.project, style = MaterialTheme.typography.bodyLarge)
            Text(spot.line, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
          }
        }
      }
    }
  }
}
