package io.github.dl4p1n.waypoint.ui.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.notes.NoteListing
import io.github.dl4p1n.waypoint.data.NoteRowData
import io.github.dl4p1n.waypoint.data.NotesInFolder
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.ShownFolder
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Everything the Notes pages show: the folders as a tree, how many notes each holds, the notes, and the lists. */
data class NotesUi(
  val folders: List<ShownFolder> = emptyList(),
  /** Notes right in each folder, not counting the folders inside it. The null key is Unfiled. */
  val counts: Map<Long?, Int> = emptyMap(),
  val rows: List<NoteRowData> = emptyList(),
  val lists: List<ListSummary> = emptyList(),
  val loaded: Boolean = false,
) {
  fun folder(id: Long): ShownFolder? = folders.firstOrNull { it.folder.id == id }

  /** A place's name as a list's title shows it, as on the PC. */
  fun title(place: Place): String =
    when (place) {
      Place.All -> "All notes"
      Place.Unfiled -> "Unfiled"
      is Place.Folder -> folder(place.id)?.folder?.name ?: "Notes"
    }

  /** "Unfiled  ·  1", or a folder's name and its count, as the PC's column labels them. */
  fun label(name: String, count: Int): String = if (count > 0) "$name  ·  $count" else name
}

/**
 * A note as its row shows it: the title, the [date] at the row's end, and the [detail] under the title ("Folder  ·
 * first line"). [line] is the two together, "Dec 8  ·  Folder  ·  first line", as the PC words it.
 */
data class NoteRow(val id: Long, val title: String, val date: String, val detail: String, val folderId: Long?) {
  val line: String get() = listOf(date, detail).filter { it.isNotEmpty() }.joinToString("  ·  ")
}

/** The Notes pages: the folder list, a list of notes, and every change to them, each with Undo where it can be undone. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotesViewModel(
  private val repo: NotesRepository,
  private val bus: NotesBus,
  lists: ListSummaries = ListSummaries.None,
) : ViewModel() {
  val state: StateFlow<NotesUi> =
    combine(repo.observeRows(), repo.observeFolders(), lists.observe()) { rows, folders, shownLists ->
        val known = folders.map { it.folder.id }.toSet()
        val counts = rows.groupingBy { row -> row.folderId?.takeIf { it in known } }.eachCount()
        NotesUi(folders, counts, rows, shownLists, loaded = true)
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotesUi())

  val search = MutableStateFlow("")

  /** The notes the search finds, in title or text, or null with no search. */
  val matches: StateFlow<Set<Long>?> =
    combine(search, repo.observeRows()) { words, _ -> words.trim() }
      .mapLatest { words -> if (words.isEmpty()) null else repo.searchIds(words) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  val messages: Flow<NoteMessage> = bus.messages

  fun say(message: NoteMessage) = bus.say(message)

  // Notes

  fun moveNote(id: Long, folderId: Long?, folderName: String) {
    viewModelScope.launch {
      val moved = repo.move(id, folderId) ?: return@launch
      say(NoteMessage("Moved ${moved.title} to $folderName") { repo.move(id, moved.from) })
    }
  }

  fun deleteNote(id: Long) {
    viewModelScope.launch {
      val note = repo.delete(id) ?: return@launch
      say(NoteMessage("Deleted ${note.title}") { repo.restore(note) })
    }
  }

  /** Makes a folder and moves the note into it, for a note with no folder to move to yet. */
  fun newFolderFor(noteId: Long, name: String, onProblem: (String?) -> Unit) {
    viewModelScope.launch {
      val made = repo.createFolder(name, null)
      onProblem(made.problem)
      if (made.problem == null) moveNote(noteId, made.id, made.name)
    }
  }

  // Folders

  fun newFolder(name: String, parentId: Long?, onProblem: (String?) -> Unit) {
    viewModelScope.launch { onProblem(repo.createFolder(name, parentId).problem) }
  }

  fun renameFolder(id: Long, name: String, onProblem: (String?) -> Unit) {
    viewModelScope.launch { onProblem(repo.renameFolder(id, name).problem) }
  }

  fun moveFolderInto(id: Long, parentId: Long?) {
    viewModelScope.launch { if (!repo.moveFolderInto(id, parentId)) say(NoteMessage("That folder can't go there.")) }
  }

  suspend fun countNotesIn(folderId: Long): Int = repo.countNotesIn(folderId)

  fun deleteFolder(id: Long, name: String, choice: NotesInFolder) {
    viewModelScope.launch {
      val deleted = repo.deleteFolder(id, choice)
      if (deleted == null) {
        if (choice == NotesInFolder.Refuse) say(NoteMessage("$name has notes in it now, so it wasn't deleted."))
        return@launch
      }
      val text = if (deleted.noteCount == 0) "Deleted the folder $name" else "Deleted the folder $name. Its notes were kept."
      say(NoteMessage(text) { repo.restoreFolder(deleted) })
    }
  }

  companion object {
    private val day = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    /** The notes in a place, newest first, each with the line the PC shows under its title. */
    fun rows(ui: NotesUi, place: Place, matches: Set<Long>?): List<NoteRow> {
      val known = ui.folders.associate { it.folder.id to it.folder.name }
      val searching = matches != null
      val inside =
        if (place is Place.Folder) {
          // A search in a folder looks in the folders inside it too.
          if (searching) NotesRepository.inside(ui.folders.map { it.folder }, place.id) else setOf(place.id)
        } else {
          emptySet()
        }
      return ui.rows
        .filter { row ->
          val folder = row.folderId?.takeIf { it in known }
          val here =
            when (place) {
              Place.All -> true
              Place.Unfiled -> folder == null
              is Place.Folder -> folder != null && folder in inside
            }
          here && (matches == null || row.id in matches)
        }
        .map { row ->
          val folder = row.folderId?.takeIf { it in known && !(place is Place.Folder && it == place.id) }?.let { known[it] }
          val date = Formats.readMoment(row.createdAt)?.let(day::format) ?: ""
          val first = NoteListing.preview(row.title, row.head)
          NoteRow(row.id, row.title, date, listOfNotNull(folder, first.ifEmpty { null }).joinToString("  ·  "), row.folderId)
        }
    }
  }
}
