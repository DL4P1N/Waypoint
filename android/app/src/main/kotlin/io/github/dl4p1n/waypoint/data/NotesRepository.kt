package io.github.dl4p1n.waypoint.data

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.notes.NoteListing
import io.github.dl4p1n.waypoint.core.notes.NoteSave
import io.github.dl4p1n.waypoint.core.notes.NoteSaving
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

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
 * Notes and their folders, each change one write. Ported from the PC's WaypointDatabase.Notes and NoteFolders: a
 * note is saved with its title or else its first line, folders nest, and deleting a folder keeps its notes.
 */
class NotesRepository(private val db: WaypointDatabase, private val clock: Now) {
  private val notes = db.notes()
  private val folders = db.noteFolders()

  private fun now(): String = Formats.storeMoment(clock.now())!!

  fun observeRows(): Flow<List<NoteRowData>> = notes.observeRows()

  /** The folders as a tree, each after the folder it's in, in the order they were put in. */
  fun observeFolders(): Flow<List<ShownFolder>> = folders.observe().map(::tree)

  suspend fun find(id: Long): NoteEntity? = notes.find(id)

  suspend fun searchIds(words: String): Set<Long> = notes.searchIds(words.trim()).toSet()

  /** Saves a new note. It goes in [folderId], or Unfiled if that's null or gone. */
  suspend fun create(title: String, body: String, folderId: Long?): Long =
    db.withTransaction {
      val folder = folderId?.takeIf { folders.find(it) != null }
      val now = now()
      notes.insert(NoteEntity(title = NoteListing.title(title, body), body = body, folderId = folder, createdAt = now, editedAt = now))
    }

  /** Saves the note's title and text. False if it's gone, so whoever was typing can keep their text as a new one. */
  suspend fun save(id: Long, title: String, body: String): Boolean = notes.save(id, NoteListing.title(title, body), body, now()) > 0

  /**
   * Saves the open note, whose editor loaded or last saved [loadedTitle] and [loadedBody]. If the note changed
   * meanwhile, such as by a sync from the PC, nothing of that is lost: what changed only there stays, and when the
   * same thing changed in both places the stored version is first kept as a note of its own (see [NoteSaving.settle]).
   * The check and the save are one write, so a sync can't land between them. Gives back what the note holds now, or
   * null if it's gone.
   */
  suspend fun save(id: Long, title: String, body: String, loadedTitle: String, loadedBody: String): NoteSave? =
    db.withTransaction {
      val stored = notes.find(id) ?: return@withTransaction null
      val save = NoteSaving.settle(title, body, loadedTitle, loadedBody, stored.title, stored.body)
      val now = now()
      if (save.copy) {
        notes.insert(NoteEntity(title = stored.title + NoteSaving.ELSEWHERE, body = stored.body, folderId = stored.folderId, createdAt = now, editedAt = now))
      }
      notes.save(id, NoteListing.title(save.title, save.body), save.body, now)
      save
    }

  /** Moves a note to a folder, or to Unfiled with null. Null back when it was already there or is gone. */
  suspend fun move(id: Long, folderId: Long?): MovedNote? =
    db.withTransaction {
      val note = notes.find(id) ?: return@withTransaction null
      if (note.folderId == folderId || folderId != null && folders.find(folderId) == null) return@withTransaction null
      notes.move(id, folderId)
      MovedNote(id, note.title, note.folderId)
    }

  /** Deletes a note, giving it back as it was so Undo can restore it. */
  suspend fun delete(id: Long): NoteEntity? =
    db.withTransaction {
      val note = notes.find(id) ?: return@withTransaction null
      notes.delete(id)
      note
    }

  /** Brings a deleted note back, the same note with the same lasting id. A folder that's gone since reads as Unfiled. */
  suspend fun restore(note: NoteEntity) {
    db.withTransaction {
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

  private suspend fun siblings(parentId: Long?): List<NoteFolderEntity> = folders.all().filter { it.parentId == parentId }

  suspend fun createFolder(name: String, parentId: Long?): FolderEdit =
    db.withTransaction {
      val clean = name.trim()
      if (parentId != null && folders.find(parentId) == null) return@withTransaction FolderEdit(0, clean, "That folder is gone.")
      nameProblem(clean, parentId, 0)?.let { return@withTransaction FolderEdit(0, clean, it) }
      val position = (siblings(parentId).maxOfOrNull { it.position } ?: -1) + 1
      val id = folders.insert(NoteFolderEntity(name = clean, parentId = parentId, position = position, createdAt = now()))
      FolderEdit(id, clean)
    }

  suspend fun renameFolder(id: Long, name: String): FolderEdit =
    db.withTransaction {
      val clean = name.trim()
      val folder = folders.find(id) ?: return@withTransaction FolderEdit(0, clean, "That folder is gone.")
      nameProblem(clean, folder.parentId, id)?.let { return@withTransaction FolderEdit(0, clean, it) }
      folders.rename(id, clean)
      FolderEdit(id, clean)
    }

  /** Moves a folder into another, or to the top level with null, at the end. Never into itself or a folder inside it. */
  suspend fun moveFolderInto(id: Long, parentId: Long?): Boolean =
    db.withTransaction {
      val all = folders.all()
      val folder = all.firstOrNull { it.id == id } ?: return@withTransaction false
      if (parentId != null && (parentId in inside(all, id) || all.none { it.id == parentId })) return@withTransaction false
      if (folder.parentId == parentId) return@withTransaction true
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
  suspend fun deleteFolder(id: Long, choice: NotesInFolder): DeletedFolder? =
    db.withTransaction {
      val all = folders.all()
      val folder = all.firstOrNull { it.id == id } ?: return@withTransaction null
      val held = notes.inFolder(id).map { it.id }
      if (choice == NotesInFolder.Refuse && held.isNotEmpty()) return@withTransaction null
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
    db.withTransaction {
      folders.insert(deleted.folder.copy(changedAt = ""))
      for (child in deleted.children) folders.find(child)?.let { folders.place(it.id, deleted.parents[child], deleted.positions[child] ?: it.position) }
      for ((folderId, position) in deleted.positions) {
        if (folderId in deleted.children) continue
        folders.find(folderId)?.let { folders.place(it.id, it.parentId, position) }
      }
      for (noteId in deleted.notes) notes.move(noteId, deleted.folder.id)
    }
  }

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
