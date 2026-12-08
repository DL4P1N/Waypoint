package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** Everything the app keeps, in one SQLite file on the phone. Nothing leaves it. */
@Database(entities = [ItemEntity::class, ReminderEntity::class, HistoryEntity::class], version = 1, exportSchema = true)
abstract class WaypointDatabase : RoomDatabase() {
  abstract fun items(): ItemDao

  abstract fun reminders(): ReminderDao

  abstract fun history(): HistoryDao

  companion object {
    fun open(context: Context): WaypointDatabase =
      Room.databaseBuilder(context.applicationContext, WaypointDatabase::class.java, "waypoint.db").build()

    /** A database that lives only in memory, for tests. */
    fun inMemory(context: Context): WaypointDatabase =
      Room.inMemoryDatabaseBuilder(context.applicationContext, WaypointDatabase::class.java).build()
  }
}
