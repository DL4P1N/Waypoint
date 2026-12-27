package io.github.dl4p1n.waypoint.notes

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.notes.NoteListing
import io.github.dl4p1n.waypoint.core.notes.NoteSave
import io.github.dl4p1n.waypoint.core.notes.NoteSaving
import io.github.dl4p1n.waypoint.data.NoteEntity
import io.github.dl4p1n.waypoint.data.NoteFolderEntity
import io.github.dl4p1n.waypoint.data.NoteRowData
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDateTime

/** What came of naming a folder. [problem] says why when nothing changed, in the PC's words. */
data class FolderEdit(val id: Long, val name: String, val problem: String? = null)

/** What happens to a folder's notes when it's deleted. Notes are never deleted along with it. */
enum class NotesInFolder {
  /** Only delete the folder if it has no notes. */
  Refuse,
  MoveToUnfiled,
  MoveToParent,
}

/** A folder in the tree, as the folder list shows it: [depth] 0 at the top level. */
data class ShownFolder(val folder: NoteFolderEntity, val depth: Int)

/** A deleted folder and where everything it held went, so Undo can put it all back. */
data class DeletedFolder(
  val folder: NoteFolderEntity,
  val notes: List<Long>,
  val children: List<Long>,
  val positions: Map<Long, Int>,
  val parents: Map<Long, Long?>,
) {
  val noteCount: Int
    get() = notes.size
}

/** A note and its folder before a move, so Undo can move it back. */
data class MovedNote(val id: Long, val title: String, val from: Long?)

/**
 * Notes and their folders on the shared database, each change one transaction, for a phone that uses the shared code
 * (the iPhone so far). It writes exactly what the Android app's NotesRepository writes for the same change (itself
 * ported from the PC's WaypointDatabase.Notes and NoteFolders): a note is saved with its title or else its first
 * line, folders nest, and deleting a folder keeps its notes. Notes write no History, on Android or the PC.
 *
 * Notes live only in the database (the notes and note_folders tables), not as files, so the iPhone keeps them in
 * `Documents/waypoint.db` with everything else. [now] is the phone's local time, passed in so nothing here reads the
 * clock on its own.
 */
class NoteStore(private val db: WaypointDatabase, private val now: () -> LocalDateTime) {
  private val notes = db.notes()
  private val folders = db.noteFolders()

  private fun stamp(): String = StoredForms.storeMoment(now())!!

  fun observeRows(): Flow<List<NoteRowData>> = notes.observeRows()

  /** The folders as a tree, each after the folder it's in, in the order they were put in. */
  fun observeFolders(): Flow<List<ShownFolder>> = folders.observe().map(::tree)

  suspend fun find(id: Long): NoteEntity? = notes.find(id)

  suspend fun searchIds(words: String): Set<Long> = notes.searchIds(words.trim()).toSet()

  /** Saves a new note. It goes in [folderId], or Unfiled if that's null or gone. */
  suspend fun create(title: String, body: String, folderId: Long?): Long = write {
    val folder = folderId?.takeIf { folders.find(it) != null }
    val at = stamp()
    notes.insert(NoteEntity(title = NoteListing.title(title, body), body = body, folderId = folder, createdAt = at, editedAt = at))
  }

  /** Saves the note's title and text. False if it's gone, so whoever was typing can keep their text as a new one. */
  suspend fun save(id: Long, title: String, body: String): Boolean = write { notes.save(id, NoteListing.title(title, body), body, stamp()) > 0 }

  /**
   * Saves the open note, whose editor loaded or last saved [loadedTitle] and [loadedBody]. If the note changed
   * meanwhile, such as by a sync from the PC, nothing of that is lost: what changed only there stays, and when the
   * same thing changed in both places the stored version is first kept as a note of its own (see [NoteSaving.settle]).
   * The check and the save are one write, so a sync can't land between them. Gives back what the note holds now, or
   * null if it's gone.
   */
  suspend fun save(id: Long, title: String, body: String, loadedTitle: String, loadedBody: String): NoteSave? = write {
    val stored = notes.find(id) ?: return@write null
    val save = NoteSaving.settle(title, body, loadedTitle, loadedBody, stored.title, stored.body)
    val at = stamp()
    if (save.copy) {
      notes.insert(NoteEntity(title = stored.title + NoteSaving.ELSEWHERE, body = stored.body, folderId = stored.folderId, createdAt = at, editedAt = at))
    }
    notes.save(id, NoteListing.title(save.title, save.body), save.body, at)
    save
  }

  /** Moves a note to a folder, or to Unfiled with null. Null back when it was already there or is gone. */
  suspend fun move(id: Long, folderId: Long?): MovedNote? = write {
    val note = notes.find(id) ?: return@write null
    if (note.folderId == folderId || folderId != null && folders.find(folderId) == null) return@write null
    notes.move(id, folderId)
    MovedNote(id, note.title, note.folderId)
  }

  /** Deletes a note, giving it back as it was so Undo can restore it. */
  suspend fun delete(id: Long): NoteEntity? = write {
    val note = notes.find(id) ?: return@write null
    notes.delete(id)
    note
  }

  /** Brings a deleted note back, the same note with the same lasting id. A folder that's gone since reads as Unfiled. */
  suspend fun restore(note: NoteEntity) {
    write {
      val folder = note.folderId?.takeIf { folders.find(it) != null }
      // The same uid, so its tombstone goes; changed_at "" so the database stamps the time it came back.
      notes.insert(note.copy(folderId = folder, changedAt = ""))
    }
  }

  // Folders

  private suspend fun nameProblem(name: String, parentId: Long?, exceptId: Long): String? {
    if (name.isEmpty()) return "A folder needs a name."
    val taken = folders.all().any { it.parentId == parentId && it.id != exceptId && it.name.equals(name, ignoreCase = true) }
    return if (taken) "There's already a folder called $name here." else null
  }

  suspend fun createFolder(name: String, parentId: Long?): FolderEdit = write {
    val clean = name.trim()
    if (parentId != null && folders.find(parentId) == null) return@write FolderEdit(0, clean, "That folder is gone.")
    nameProblem(clean, parentId, 0)?.let { return@write FolderEdit(0, clean, it) }
    val position = (folders.all().filter { it.parentId == parentId }.maxOfOrNull { it.position } ?: -1) + 1
    val id = folders.insert(NoteFolderEntity(name = clean, parentId = parentId, position = position, createdAt = stamp()))
    FolderEdit(id, clean)
  }

  suspend fun renameFolder(id: Long, name: String): FolderEdit = write {
    val clean = name.trim()
    val folder = folders.find(id) ?: return@write FolderEdit(0, clean, "That folder is gone.")
    nameProblem(clean, folder.parentId, id)?.let { return@write FolderEdit(0, clean, it) }
    folders.rename(id, clean)
    FolderEdit(id, clean)
  }

  /** Moves a folder into another, or to the top level with null, at the end. Never into itself or a folder inside it. */
  suspend fun moveFolderInto(id: Long, parentId: Long?): Boolean = write {
    val all = folders.all()
    val folder = all.firstOrNull { it.id == id } ?: return@write false
    if (parentId != null && (parentId in inside(all, id) || all.none { it.id == parentId })) return@write false
    if (folder.parentId == parentId) return@write true
    val position = (all.filter { it.parentId == parentId }.maxOfOrNull { it.position } ?: -1) + 1
    folders.place(id, parentId, position)
    renumber(all.filter { it.parentId == folder.parentId && it.id != id }.map { it.id })
    true
  }

  private suspend fun renumber(ids: List<Long>) {
    val current = folders.all().associateBy { it.id }
    ids.forEachIndexed { index, folderId ->
      val folder = current[folderId] ?: return@forEachIndexed
      if (folder.position != index) folders.place(folderId, folder.parentId, index)
    }
  }

  /** How many notes are right in the folder, not counting the folders inside it. */
  suspend fun countNotesIn(folderId: Long): Int = notes.inFolder(folderId).size

  /**
   * Deletes a folder. Its notes go where [choice] says, and with Refuse a folder that still has notes stays (null
   * back). Folders inside it move up a level in its place, so nothing in them is lost.
   */
  suspend fun deleteFolder(id: Long, choice: NotesInFolder): DeletedFolder? = write {
    val all = folders.all()
    val folder = all.firstOrNull { it.id == id } ?: return@write null
    val held = notes.inFolder(id).map { it.id }
    if (choice == NotesInFolder.Refuse && held.isNotEmpty()) return@write null
    val children = all.filter { it.parentId == id }.sortedWith(compareBy({ it.position }, { it.id }))
    val siblings = all.filter { it.parentId == folder.parentId }.sortedWith(compareBy({ it.position }, { it.id })).toMutableList()
    val positions = (children + siblings).associate { it.id to it.position }
    val parents = children.associate { it.id to it.parentId }
    val spot = siblings.indexOfFirst { it.id == id }
    siblings.removeAt(spot)
    siblings.addAll(spot, children)
    notes.moveAll(id, if (choice == NotesInFolder.MoveToParent) folder.parentId else null)
    for (child in children) folders.place(child.id, folder.parentId, child.position)
    folders.delete(id)
    renumber(siblings.map { it.id })
    DeletedFolder(folder, held, children.map { it.id }, positions, parents)
  }

  /** Undo for [deleteFolder]: the same folder back, with its notes and the folders that were in it. */
  suspend fun restoreFolder(deleted: DeletedFolder) {
    write {
      folders.insert(deleted.folder.copy(changedAt = ""))
      for (child in deleted.children) folders.find(child)?.let { folders.place(it.id, deleted.parents[child], deleted.positions[child] ?: it.position) }
      for ((folderId, position) in deleted.positions) {
        if (folderId in deleted.children) continue
        folders.find(folderId)?.let { folders.place(it.id, it.parentId, position) }
      }
      for (noteId in deleted.notes) notes.move(noteId, deleted.folder.id)
    }
  }

  /** Puts in made-up folders and notes for a test launch (NotesDemo), folders first so the notes can name them. */
  suspend fun insertDemo(demo: NotesDemo.Demo) {
    write {
      val ids = HashMap<String, Long>()
      for (folder in demo.folders) {
        val parent = folder.parent?.let { ids[it] }
        val position = (folders.all().filter { it.parentId == parent }.maxOfOrNull { it.position } ?: -1) + 1
        ids[folder.name] = folders.insert(NoteFolderEntity(name = folder.name, parentId = parent, position = position, createdAt = folder.createdAt))
      }
      for (note in demo.notes) {
        notes.insert(
          NoteEntity(
            title = NoteListing.title(note.title, note.body),
            body = note.body,
            folderId = note.folder?.let { ids[it] },
            createdAt = note.createdAt,
            editedAt = note.createdAt,
          )
        )
      }
    }
  }

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }

  companion object {
    /** The folders as a tree: each folder's own folders right under it, in their order, deeper by one. */
    fun tree(all: List<NoteFolderEntity>): List<ShownFolder> {
      val byParent = all.groupBy { it.parentId }.mapValues { (_, list) -> list.sortedWith(compareBy({ it.position }, { it.id })) }
      val known = all.map { it.id }.toSet()
      val shown = ArrayList<ShownFolder>()
      fun walk(parent: Long?, depth: Int) {
        for (folder in byParent[parent].orEmpty()) {
          shown.add(ShownFolder(folder, depth))
          walk(folder.id, depth + 1)
        }
      }
      walk(null, 0)
      // A folder whose parent is gone shows at the top, so it's never lost.
      for (folder in all) if (folder.parentId != null && folder.parentId !in known && shown.none { it.folder.id == folder.id }) {
        shown.add(ShownFolder(folder, 0))
        walk(folder.id, 1)
      }
      return shown
    }

    /** The folder and every folder inside it, which it can't be moved into. */
    fun inside(all: List<NoteFolderEntity>, folderId: Long): Set<Long> {
      val found = mutableSetOf(folderId)
      var grew = true
      while (grew) {
        grew = false
        for (folder in all) if (folder.parentId != null && folder.parentId in found && found.add(folder.id)) grew = true
      }
      return found
    }
  }
}
