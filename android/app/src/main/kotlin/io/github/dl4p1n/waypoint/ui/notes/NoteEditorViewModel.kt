package io.github.dl4p1n.waypoint.ui.notes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.notes.NoteSave
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.ShownFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One note open to edit, saved shortly after typing stops, as on the PC, and again when it's closed. A new note
 * ([noteId] 0) is made in [folderId] on its first save, so opening + and leaving makes nothing. If the note changes
 * elsewhere while it's open, such as on the PC, a save never writes over that: see [NotesRepository.save].
 */
class NoteEditorViewModel(
  private val repo: NotesRepository,
  private val bus: NotesBus,
  noteId: Long,
  private val folderId: Long?,
  /** Where the last save runs once the screen has gone, so closing the note never loses what was typed. */
  private val outlive: CoroutineScope,
  private val pause: Long = 800,
) : ViewModel() {
  var id = noteId
    private set
  var title by mutableStateOf("")
    private set
  var editor by mutableStateOf<EditorState?>(null)
    private set
  var raw by mutableStateOf(false)
    private set

  /** Shown as "Saved" once what's on screen is saved. */
  var saved by mutableStateOf(false)
    private set
  var gone by mutableStateOf(false)
    private set

  val folders: StateFlow<List<ShownFolder>> = repo.observeFolders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
  private var place: Long? by mutableStateOf(folderId)

  /** When the note was last changed, as stored, or null for a new note. Shown under the title. */
  var editedAt by mutableStateOf<String?>(null)
    private set
  private var savedTitle = ""
  private var savedBody = ""
  private var saving: Job? = null
  private val writes = Mutex()

  /** Set once the note is deleted, so nothing typed or still waiting saves it again as a new note. */
  private var deleted = false

  init {
    viewModelScope.launch {
      val note = if (noteId > 0) repo.find(noteId) else null
      if (noteId > 0 && note == null) gone = true
      title = note?.title ?: ""
      savedTitle = title
      savedBody = note?.body ?: ""
      place = note?.folderId ?: folderId
      editedAt = note?.editedAt
      editor = EditorState(savedBody, raw = false, onEdited = ::changed)
    }
  }

  fun changeTitle(text: String) {
    title = text
    changed()
  }

  private fun changed() {
    saved = false
    saving?.cancel()
    saving = viewModelScope.launch {
      delay(pause)
      save()
    }
  }

  /** Saves now what's on screen, if it changed. */
  suspend fun save() {
    val body = editor?.markdown ?: return
    write(title, body)
  }

  private suspend fun write(title: String, body: String) {
    writes.withLock {
      if (deleted) return
      if (title == savedTitle && body == savedBody) {
        if (id != 0L) saved = true
        return
      }
      if (id == 0L) {
        if (title.isBlank() && body.isBlank()) return
        id = repo.create(title, body, place)
        savedTitle = title
        savedBody = body
      } else {
        val kept = repo.save(id, title, body, savedTitle, savedBody)
        if (kept == null) {
          // It was deleted meanwhile, so what was typed is kept as a new note.
          id = repo.create(title, body, place)
          savedTitle = title
          savedBody = body
        } else {
          showKept(title, body, kept)
        }
      }
      saved = true
      editedAt = repo.find(id)?.editedAt ?: editedAt
    }
  }

  /**
   * After a save of [title] and [body] left the note holding [kept]: a title or text that changed only elsewhere, such
   * as on the PC, stayed as it came in, so the editor shows it now. If more was typed since the save began, the editor
   * is left alone and still counts as holding what it loaded, so the next save keeps what came in as a note of its own
   * rather than writing over it.
   */
  private fun showKept(title: String, body: String, kept: NoteSave) {
    if (kept.body == body) {
      savedBody = body
    } else if (editor?.markdown == body) {
      savedBody = kept.body
      editor = EditorState(kept.body, raw = raw, onEdited = ::changed)
    }
    if (kept.title == title) {
      savedTitle = title
    } else if (this.title == title) {
      savedTitle = kept.title
      this.title = kept.title
    }
  }

  /** Show Markdown, or Show formatted: the same note, read again the other way. */
  fun toggleMarkdown() {
    val body = editor?.markdown ?: return
    raw = !raw
    editor = EditorState(body, raw = raw, onEdited = ::changed)
  }

  /** Saves what was typed first, so it's there to bring back with Undo, then deletes the note. */
  fun delete(then: () -> Unit) {
    viewModelScope.launch {
      saving?.cancel()
      save()
      val note = if (id != 0L) repo.delete(id) else null
      deleted = true
      if (note != null) bus.say(NoteMessage("Deleted ${note.title}") { repo.restore(note) })
      then()
    }
  }

  /** Moves the note to a folder, saying so on the editor's own bar with [show]. */
  fun move(folderId: Long?, folderName: String, show: (NoteMessage) -> Unit) {
    viewModelScope.launch {
      saving?.cancel()
      save()
      if (id == 0L) {
        place = folderId
        return@launch
      }
      val moved = repo.move(id, folderId) ?: return@launch
      place = folderId
      show(NoteMessage("Moved ${moved.title} to $folderName") {
        repo.move(moved.id, moved.from)
        place = moved.from
      })
    }
  }

  /** The folder the note is in, or null for Unfiled. */
  val currentFolder: Long?
    get() = place

  override fun onCleared() {
    saving?.cancel()
    if (deleted) return
    val body = editor?.markdown ?: return
    val title = title
    outlive.launch { write(title, body) }
  }
}
