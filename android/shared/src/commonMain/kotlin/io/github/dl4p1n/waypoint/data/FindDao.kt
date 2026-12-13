package io.github.dl4p1n.waypoint.data

import androidx.room.Dao
import androidx.room.Query

/** Find anywhere's reads: every open item, and every note's whole text. */
@Dao
interface FindDao {
  @Query("SELECT * FROM items WHERE done = 0 AND canceled = 0") suspend fun openItems(): List<ItemEntity>

  @Query("SELECT * FROM notes") suspend fun notes(): List<NoteEntity>
}
