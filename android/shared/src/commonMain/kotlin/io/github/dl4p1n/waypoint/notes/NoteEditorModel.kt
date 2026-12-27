package io.github.dl4p1n.waypoint.notes

import io.github.dl4p1n.waypoint.core.notes.NoteSave
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the open note shows. */
data class NoteEditorState(
  val loaded: Boolean = false,
  /** The note was asked for by id and isn't there; what's typed is kept as a new note. */
  val gone: Boolean = false,
  val title: String = "",
  /** Show Markdown: the note's Markdown as it's written, rather than formatted. */
  val raw: Boolean = false,
  /** Shown as "Saved" once what's on screen is saved. */
  val saved: Boolean = false,
  /** The folder the note is in, or null for Unfiled. */
  val folderId: Long? = null,
  /** The Markdown for the editor to load, and a count that goes up each time it's to load it again. */
  val body: String = "",
  val load: Int = 0,
)

/**
 * One note open to edit, the Android app's NoteEditorViewModel with no UI in it: saved [pause] ms after typing stops,
 * as on the PC and Android, and again when it's closed. A new note (id 0) is made in its folder on its first save, so
 * opening a new one and leaving makes nothing. If the note is deleted elsewhere meanwhile, what was typed is kept as a
 * new note. If it changes elsewhere meanwhile, such as on the PC, a save never writes over that: see [NoteStore.save].
 *
 * The screen's editor holds the text: the screen [attach]es a reader of its Markdown, and calls [changed] when it
 * changes. The Markdown is only read when saving, so a key costs the same in a long note as in a short one.
 */
class NoteEditorModel(
  private val store: NoteStore,
  private val scope: CoroutineScope,
  noteId: Long,
  folderId: Long?,
  private val say: (NotesBar) -> Unit,
  private val pause: Long = PAUSE,
) {
  private val shown = MutableStateFlow(NoteEditorState(folderId = folderId))
  val state: StateFlow<NoteEditorState> = shown.asStateFlow()

  /** The note's id, 0 until a new note's first save. */
  var id = noteId
    private set

  private var text: (() -> String)? = null
  private var savedTitle = ""
  private var savedBody = ""
  internal var saving: Job? = null
    private set
  private val writes = Mutex()

  /** Set once the note is deleted, so nothing typed or still waiting saves it again as a new note. */
  private var deleted = false

  private val loading: Job =
    scope.launch {
      val note = if (noteId > 0) store.find(noteId) else null
      savedTitle = note?.title ?: ""
      savedBody = note?.body ?: ""
      shown.update {
        it.copy(
          loaded = true,
          gone = noteId > 0 && note == null,
          title = savedTitle,
          body = savedBody,
          folderId = note?.folderId ?: folderId,
          load = it.load + 1,
        )
      }
    }

  /** Waits until the note is read, for a test. */
  suspend fun awaitLoaded() {
    loading.join()
    shown.first { it.loaded }
  }

  /** The editor showing the note: [markdown] reads what it holds now. */
  fun attach(markdown: () -> String) {
    text = markdown
  }

  fun changeTitle(title: String) {
    shown.update { it.copy(title = title.replace('\n', ' ')) }
    changed()
  }

  /** The text changed: it's saved once typing stops for a moment. */
  fun changed() {
    shown.update { it.copy(saved = false) }
    saving?.cancel()
    saving =
      scope.launch {
        delay(pause)
        save()
      }
  }

  /** Saves now what's on screen, if it changed. */
  suspend fun save() {
    val body = text?.invoke() ?: return
    write(shown.value.title, body)
  }

  private suspend fun write(title: String, body: String) {
    writes.withLock {
      if (deleted) return
      if (title == savedTitle && body == savedBody) {
        if (id != 0L) shown.update { it.copy(saved = true) }
        return
      }
      val place = shown.value.folderId
      if (id == 0L) {
        if (title.isBlank() && body.isBlank()) return
        id = store.create(title, body, place)
        savedTitle = title
        savedBody = body
      } else {
        val kept = store.save(id, title, body, savedTitle, savedBody)
        if (kept == null) {
          // It was deleted meanwhile, so what was typed is kept as a new note.
          id = store.create(title, body, place)
          savedTitle = title
          savedBody = body
        } else {
          showKept(title, body, kept)
        }
      }
      shown.update { it.copy(saved = true) }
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
    } else if (text?.invoke() == body) {
      savedBody = kept.body
      shown.update { it.copy(body = kept.body, load = it.load + 1) }
    }
    if (kept.title == title) {
      savedTitle = title
    } else if (shown.value.title == title) {
      savedTitle = kept.title
      shown.update { it.copy(title = kept.title) }
    }
  }

  /** Show Markdown, or Show formatted: the same note, loaded again the other way. */
  fun toggleMarkdown() {
    val body = text?.invoke() ?: return
    shown.update { it.copy(raw = !it.raw, body = body, load = it.load + 1) }
  }

  /** Saves what was typed first, so it's there to bring back with Undo, then deletes the note. */
  fun delete(then: () -> Unit): Job =
    scope.launch {
      saving?.cancel()
      save()
      val note = if (id != 0L) store.delete(id) else null
      deleted = true
      if (note != null) say(NotesBar(NoteWords.deleted(note.title)) { store.restore(note) })
      then()
    }

  /** Moves the note to a folder, or to Unfiled with null, saying so on the bar with Undo. */
  fun move(folderId: Long?, folderName: String): Job =
    scope.launch {
      saving?.cancel()
      save()
      if (id == 0L) {
        shown.update { it.copy(folderId = folderId) }
        return@launch
      }
      val moved = store.move(id, folderId) ?: return@launch
      shown.update { it.copy(folderId = folderId) }
      say(
        NotesBar(NoteWords.moved(moved.title, folderName)) {
          store.move(moved.id, moved.from)
          shown.update { it.copy(folderId = moved.from) }
        }
      )
    }

  /** The note closes: anything still waiting is saved now, in the app's scope, so closing never loses what was typed. */
  fun close(): Job? {
    saving?.cancel()
    if (deleted) return null
    val body = text?.invoke() ?: return null
    val title = shown.value.title
    return scope.launch { write(title, body) }
  }

  companion object {
    /** How long typing stops before the note saves, as on the PC and Android. */
    const val PAUSE = 800L
  }
}
