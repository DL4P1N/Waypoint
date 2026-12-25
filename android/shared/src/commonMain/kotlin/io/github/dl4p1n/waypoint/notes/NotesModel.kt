package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.spots.SavedSpotRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The bar at the top of the Notes pages after a change: what happened, and Undo when it can be taken back. */
data class NotesBar(val text: String, val undo: (suspend () -> Unit)? = null)

/**
 * The Notes pages' logic with no UI in it, for any Compose screen to draw: the folder list, a place's notes with a
 * search over them, the note open to edit, and every change, each followed by the bar that says what happened (with
 * Undo where it can be undone), as the Android app's NotesViewModel and the PC do. Which page shows is kept here
 * too: the folder list, a [place]'s notes, and over either an [editor]. Work runs in [scope], which the screen's owner
 * keeps for as long as the app lives, so a note closing still saves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotesModel(private val store: NoteStore, private val scope: CoroutineScope, private val pause: Long = NoteEditorModel.PAUSE) {
  val state: StateFlow<NotesState> =
    combine(store.observeRows(), store.observeFolders(), NoteRows::state).stateIn(scope, SharingStarted.Eagerly, NotesState())

  private val words = MutableStateFlow("")

  /** The search box's words. */
  val search: StateFlow<String> = words.asStateFlow()

  /** The notes the search finds, in title or text, or null with no search. */
  val matches: StateFlow<Set<Long>?> =
    combine(words, store.observeRows()) { typed, _ -> typed.trim() }
      .mapLatest { typed -> if (typed.isEmpty()) null else store.searchIds(typed) }
      .stateIn(scope, SharingStarted.Eagerly, null)

  private val shownPlace = MutableStateFlow<Place?>(null)
  private val shownEditor = MutableStateFlow<NoteEditorModel?>(null)
  private val shownBar = MutableStateFlow<NotesBar?>(null)

  /** The list of notes showing, or null for the folder list. */
  val place: StateFlow<Place?> = shownPlace.asStateFlow()

  /** The note open to edit, over whatever list it was opened from. */
  val editor: StateFlow<NoteEditorModel?> = shownEditor.asStateFlow()

  private val shownSpots = MutableStateFlow(false)

  /** Whether Saved spots shows, the list of what Save my spot kept. */
  val spotsOpen: StateFlow<Boolean> = shownSpots.asStateFlow()

  val bar: StateFlow<NotesBar?> = shownBar.asStateFlow()

  // Pages

  /** Shows a place's notes, with a fresh search. */
  fun openPlace(place: Place) {
    words.value = ""
    shownSpots.value = false
    shownPlace.value = place
  }

  /** Shows Saved spots. */
  fun openSpots() {
    words.value = ""
    shownPlace.value = null
    shownSpots.value = true
  }

  /** Opens a note to edit, or with id 0 a new one that's made in [folderId] on its first save. */
  fun openNote(id: Long, folderId: Long? = null): NoteEditorModel {
    shownEditor.value?.close()
    val editor = NoteEditorModel(store, scope, id, folderId, ::say, pause)
    shownEditor.value = editor
    return editor
  }

  /** A new note, in the folder whose list is showing, or Unfiled. */
  fun newNote(): NoteEditorModel = openNote(0, (shownPlace.value as? Place.Folder)?.id)

  /** Back: the note closes (saved), or the list goes back to the folder list. False when there's nowhere to go back to. */
  fun back(): Boolean {
    val editor = shownEditor.value
    if (editor != null) {
      editor.close()
      shownEditor.value = null
      return true
    }
    if (shownPlace.value != null || shownSpots.value) {
      shownPlace.value = null
      shownSpots.value = false
      words.value = ""
      return true
    }
    return false
  }

  fun setSearch(text: String) {
    words.value = text
  }

  /** The rows the list showing has, for its place and search. */
  fun rows(ui: NotesState, place: Place, matches: Set<Long>?): List<NoteRow> = NoteRows.rows(ui, place, matches)

  /** A folder deleted from its own list leaves nothing to show there, so the list goes back to the folders. */
  fun placeGone(ui: NotesState): Boolean {
    val place = shownPlace.value as? Place.Folder ?: return false
    if (!ui.loaded || ui.folder(place.id) != null) return false
    shownPlace.value = null
    return true
  }

  // Notes

  fun moveNote(id: Long, folderId: Long?, folderName: String) {
    scope.launch {
      val moved = store.move(id, folderId) ?: return@launch
      say(NotesBar(NoteWords.moved(moved.title, folderName)) { store.move(id, moved.from) })
    }
  }

  fun deleteNote(id: Long) {
    scope.launch {
      val note = store.delete(id) ?: return@launch
      say(NotesBar(NoteWords.deleted(note.title)) { store.restore(note) })
    }
  }

  /** Makes a folder and moves the note into it, for a note with no folder to move to yet. */
  fun newFolderFor(noteId: Long, name: String, onProblem: (String?) -> Unit) {
    scope.launch {
      val made = store.createFolder(name, null)
      onProblem(made.problem)
      if (made.problem == null) {
        val moved = store.move(noteId, made.id) ?: return@launch
        say(NotesBar(NoteWords.moved(moved.title, made.name)) { store.move(noteId, moved.from) })
      }
    }
  }

  // Folders

  fun newFolder(name: String, parentId: Long?, onProblem: (String?) -> Unit) {
    scope.launch { onProblem(store.createFolder(name, parentId).problem) }
  }

  fun renameFolder(id: Long, name: String, onProblem: (String?) -> Unit) {
    scope.launch { onProblem(store.renameFolder(id, name).problem) }
  }

  fun moveFolderInto(id: Long, parentId: Long?) {
    scope.launch { if (!store.moveFolderInto(id, parentId)) say(NotesBar(NoteWords.CANT_MOVE_FOLDER)) }
  }

  /**
   * Delete folder: an empty one goes at once; for one with notes [ask] is told how many, to ask where they go, and
   * [deleteFolder] does the rest.
   */
  fun deleteFolderOrAsk(id: Long, name: String, ask: (notes: Int) -> Unit) {
    scope.launch {
      val notes = store.countNotesIn(id)
      if (notes == 0) deleteFolder(id, name, NotesInFolder.Refuse) else ask(notes)
    }
  }

  fun deleteFolder(id: Long, name: String, choice: NotesInFolder) {
    scope.launch {
      val deleted = store.deleteFolder(id, choice)
      if (deleted == null) {
        if (choice == NotesInFolder.Refuse) say(NotesBar(NoteWords.folderNotDeleted(name)))
        return@launch
      }
      say(NotesBar(NoteWords.deletedFolder(name, deleted.noteCount)) { store.restoreFolder(deleted) })
    }
  }

  // The bar

  /** The bar's Undo: takes back the change it was about, once. */
  fun undo() {
    val undo = shownBar.value?.undo ?: return
    shownBar.value = null
    scope.launch { undo() }
  }

  fun closeBar() {
    shownBar.value = null
  }

  private fun say(bar: NotesBar) {
    shownBar.value = bar
  }

  // Test launches

  /** Opens a list by name for a test launch: "All", "Unfiled", "Saved spots", or a folder's name. False when there's no such place. */
  suspend fun openPlaceNamed(name: String): Boolean {
    if (name.equals(SavedSpotRow.TITLE, ignoreCase = true)) {
      openSpots()
      return true
    }
    val place =
      when {
        name.equals(NoteWords.ALL, ignoreCase = true) || name.equals(NoteWords.ALL_NOTES, ignoreCase = true) -> Place.All
        name.equals(NoteWords.UNFILED, ignoreCase = true) -> Place.Unfiled
        else -> store.observeFolders().first().firstOrNull { it.folder.name.equals(name, ignoreCase = true) }?.let { Place.Folder(it.folder.id) }
      } ?: return false
    openPlace(place)
    return true
  }

  /** Opens the newest note with this title for a test launch. False when there's none. */
  suspend fun openNoteTitled(title: String): Boolean {
    val row = store.observeRows().first().firstOrNull { it.title.equals(title, ignoreCase = true) } ?: return false
    openNote(row.id)
    return true
  }
}
