package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Everything the app keeps, in one SQLite file on the phone. Nothing leaves it.
 *
 * To add a table: add its entity to the list below, a DAO getter, its name to Sync.TABLES, and a migration in
 * Migrations.kt; then raise [VERSION] by one. See android/CONTRIBUTING-android.md.
 */
@Database(
  entities =
    [
      ItemEntity::class,
      ReminderEntity::class,
      HistoryEntity::class,
      NoteEntity::class,
      NoteFolderEntity::class,
      // Keep tombstones last, so clearing every table doesn't leave the others' tombstones behind.
      TombstoneEntity::class,
    ],
  version = WaypointDatabase.VERSION,
  exportSchema = true,
)
abstract class WaypointDatabase : RoomDatabase() {
  abstract fun items(): ItemDao

  abstract fun reminders(): ReminderDao

  abstract fun history(): HistoryDao

  abstract fun tombstones(): TombstoneDao

  abstract fun notes(): NoteDao

  abstract fun noteFolders(): NoteFolderDao

  companion object {
    const val VERSION = 3
    const val FILE_NAME = "waypoint.db"

    fun open(context: Context): WaypointDatabase =
      Room.databaseBuilder(context.applicationContext, WaypointDatabase::class.java, FILE_NAME).setUp().build()

    /** A database that lives only in memory, for tests. It has the same triggers as the real one. */
    fun inMemory(context: Context): WaypointDatabase =
      Room.inMemoryDatabaseBuilder(context.applicationContext, WaypointDatabase::class.java).setUp().build()

    private fun Builder<WaypointDatabase>.setUp(): Builder<WaypointDatabase> =
      addMigrations(*Migrations.ALL).addCallback(
        object : Callback() {
          override fun onOpen(db: SupportSQLiteDatabase) {
            Sync.installTriggers(db)
          }
        }
      )
  }
}
