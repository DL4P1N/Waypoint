package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * A note: its title, and its body as Markdown, exactly as the PC keeps it, so it can sync byte for byte later.
 * folder_id is a note_folders row, or null for Unfiled. Times are local, "2026-12-08T14:05:09", as the PC writes them.
 */
@Entity(tableName = "notes", indices = [Index("folder_id"), Index(value = ["uid"], unique = true)])
data class NoteEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val title: String,
  val body: String,
  @ColumnInfo(name = "folder_id") val folderId: Long? = null,
  @ColumnInfo(name = "created_at") val createdAt: String,
  @ColumnInfo(name = "edited_at") val editedAt: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A notes folder. parent_id is the folder it's in, or null at the top; position orders it among its neighbours. */
@Entity(tableName = "note_folders", indices = [Index("parent_id"), Index(value = ["uid"], unique = true)])
data class NoteFolderEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  @ColumnInfo(name = "parent_id") val parentId: Long? = null,
  val position: Int = 0,
  @ColumnInfo(name = "created_at") val createdAt: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** A note as a list of notes needs it: the start of its body is enough for the line under the title. */
data class NoteRowData(
  val id: Long,
  val title: String,
  val head: String,
  @ColumnInfo(name = "folder_id") val folderId: Long?,
  @ColumnInfo(name = "created_at") val createdAt: String,
)

@Dao
interface NoteDao {
  /** Newest first, in the order they were made, so editing one doesn't move it. */
  @Query("SELECT id, title, substr(body, 1, 4000) AS head, folder_id, created_at FROM notes ORDER BY id DESC")
  fun observeRows(): Flow<List<NoteRowData>>

  @Query("SELECT * FROM notes WHERE id = :id") suspend fun find(id: Long): NoteEntity?

  @Query("SELECT * FROM notes WHERE folder_id = :folderId") suspend fun inFolder(folderId: Long): List<NoteEntity>

  /** The notes whose title or text has [words] in it, any case. */
  @Query("SELECT id FROM notes WHERE title LIKE '%' || :words || '%' OR body LIKE '%' || :words || '%'")
  suspend fun searchIds(words: String): List<Long>

  @Insert suspend fun insert(note: NoteEntity): Long

  @Update suspend fun update(note: NoteEntity)

  @Query("UPDATE notes SET title = :title, body = :body, edited_at = :now WHERE id = :id")
  suspend fun save(id: Long, title: String, body: String, now: String): Int

  @Query("UPDATE notes SET folder_id = :folderId WHERE id = :id") suspend fun move(id: Long, folderId: Long?): Int

  @Query("UPDATE notes SET folder_id = :to WHERE folder_id = :from") suspend fun moveAll(from: Long, to: Long?)

  @Query("DELETE FROM notes WHERE id = :id") suspend fun delete(id: Long): Int
}

@Dao
interface NoteFolderDao {
  @Query("SELECT * FROM note_folders ORDER BY position, id") fun observe(): Flow<List<NoteFolderEntity>>

  @Query("SELECT * FROM note_folders ORDER BY position, id") suspend fun all(): List<NoteFolderEntity>

  @Query("SELECT * FROM note_folders WHERE id = :id") suspend fun find(id: Long): NoteFolderEntity?

  @Insert suspend fun insert(folder: NoteFolderEntity): Long

  @Update suspend fun update(folder: NoteFolderEntity)

  @Query("UPDATE note_folders SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)

  @Query("UPDATE note_folders SET parent_id = :parentId, position = :position WHERE id = :id")
  suspend fun place(id: Long, parentId: Long?, position: Int)

  @Query("DELETE FROM note_folders WHERE id = :id") suspend fun delete(id: Long)
}
