package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import io.github.dl4p1n.waypoint.data.cards.AfterThisEntity
import io.github.dl4p1n.waypoint.data.cards.CardDao
import io.github.dl4p1n.waypoint.data.cards.ReminderCardEntity
import io.github.dl4p1n.waypoint.data.session.SavedSpotDao
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import io.github.dl4p1n.waypoint.data.session.SessionDao
import io.github.dl4p1n.waypoint.data.session.SessionEntity

/** Everything the app keeps, in one SQLite file on the phone. Nothing leaves it. */
@Database(
  entities =
    [
      ItemEntity::class,
      ReminderEntity::class,
      HistoryEntity::class,
      SessionEntity::class,
      SavedSpotEntity::class,
      ReminderCardEntity::class,
      AfterThisEntity::class,
    ],
  version = 2,
  exportSchema = true,
)
abstract class WaypointDatabase : RoomDatabase() {
  abstract fun items(): ItemDao

  abstract fun reminders(): ReminderDao

  abstract fun history(): HistoryDao

  abstract fun sessions(): SessionDao

  abstract fun savedSpots(): SavedSpotDao

  abstract fun cards(): CardDao

  companion object {
    fun open(context: Context): WaypointDatabase =
      Room.databaseBuilder(context.applicationContext, WaypointDatabase::class.java, "waypoint.db").addMigrations(*MIGRATIONS).build()

    /** A database that lives only in memory, for tests. */
    fun inMemory(context: Context): WaypointDatabase =
      Room.inMemoryDatabaseBuilder(context.applicationContext, WaypointDatabase::class.java).build()

    val MIGRATIONS: Array<Migration> = arrayOf(CardsAndSessions.migration(1, 2))
  }
}
