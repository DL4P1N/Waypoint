package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * To do's filters, with the PC's table and column names. Rows are never deleted: a removed filter gets removed_at, so
 * its items show under Personal and Undo puts everything back. Items point at a filter with items.filter_id.
 */
@Entity(tableName = "todo_filters", indices = [Index(value = ["uid"], unique = true)])
data class TodoFilterEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  /** "Personal" or "Custom", as FilterSource. */
  val source: String,
  @ColumnInfo(defaultValue = "0") val position: Int = 0,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

@Dao
interface TodoFilterDao {
  @Query("SELECT * FROM todo_filters WHERE removed_at IS NULL ORDER BY position, id") fun observeActive(): Flow<List<TodoFilterEntity>>

  @Query("SELECT * FROM todo_filters WHERE removed_at IS NULL ORDER BY position, id") suspend fun active(): List<TodoFilterEntity>

  @Insert suspend fun insert(filter: TodoFilterEntity): Long

  @Query("UPDATE todo_filters SET removed_at = :at WHERE id = :id AND source = 'Custom' AND removed_at IS NULL")
  suspend fun remove(id: Long, at: String): Int

  @Query("UPDATE todo_filters SET removed_at = NULL WHERE id = :id") suspend fun restore(id: Long)

  @Query("UPDATE items SET filter_id = :filterId WHERE id = :itemId") suspend fun file(itemId: Long, filterId: Long?): Int
}
