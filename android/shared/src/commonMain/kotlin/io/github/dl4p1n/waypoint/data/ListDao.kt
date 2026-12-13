package io.github.dl4p1n.waypoint.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** The Lists page's reads and writes, with the PC's queries (WaypointDatabase.Lists.cs). */
@Dao
interface ListDao {
  /** The lists that aren't deleted, in the order they were put in. Lists never moved come after, by name. */
  @Query("SELECT * FROM lists WHERE archived_at IS NULL ORDER BY position IS NULL, position, name")
  fun observeLists(): Flow<List<ListEntity>>

  @Query("SELECT * FROM lists WHERE archived_at IS NULL ORDER BY position IS NULL, position, name")
  suspend fun lists(): List<ListEntity>

  /** A list by name, deleted or not. Names match whatever their case. */
  @Query("SELECT * FROM lists WHERE name = :name") suspend fun findList(name: String): ListEntity?

  @Insert suspend fun insertList(list: ListEntity): Long

  @Update suspend fun updateList(list: ListEntity)

  /** Every entry still on a list that isn't deleted, each list's in its own order. */
  @Query(
    """
    SELECT e.id, l.name AS list_name, e.text, e.done FROM list_entries e JOIN lists l ON l.id = e.list_id
    WHERE l.archived_at IS NULL AND e.removed_at IS NULL
    ORDER BY l.id, e.position IS NULL, e.position, e.id
    """
  )
  fun observeEntries(): Flow<List<EntryRow>>

  @Query(
    """
    SELECT * FROM list_entries WHERE list_id = :listId AND removed_at IS NULL
    ORDER BY position IS NULL, position, id
    """
  )
  suspend fun entries(listId: Long): List<ListEntryEntity>

  @Query("SELECT * FROM list_entries WHERE id = :id") suspend fun findEntry(id: Long): ListEntryEntity?

  @Insert suspend fun insertEntry(entry: ListEntryEntity): Long

  @Update suspend fun updateEntry(entry: ListEntryEntity)

  @Query("UPDATE list_entries SET position = :position WHERE id = :id AND list_id = :listId")
  suspend fun moveEntry(listId: Long, id: Long, position: Int)

  @Query("UPDATE lists SET position = :position WHERE id = :id") suspend fun moveList(id: Long, position: Int)

  /** Shopping: the open Shopping items, in the order they were added, as on the PC. */
  @Query("SELECT id, title FROM items WHERE kind = 'Shopping' AND done = 0 AND canceled = 0 ORDER BY id")
  fun observeShopping(): Flow<List<ShoppingRow>>

  @Query("SELECT id, title FROM items WHERE kind = 'Shopping' AND done = 0 AND canceled = 0 ORDER BY id")
  suspend fun shopping(): List<ShoppingRow>
}
