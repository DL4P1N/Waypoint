package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarDao
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.CalendarReadEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularScheduleDao
import io.github.dl4p1n.waypoint.data.cards.AfterThisEntity
import io.github.dl4p1n.waypoint.data.cards.CardDao
import io.github.dl4p1n.waypoint.data.cards.ReminderCardEntity
import io.github.dl4p1n.waypoint.data.session.SavedSpotDao
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import io.github.dl4p1n.waypoint.data.session.SessionDao
import io.github.dl4p1n.waypoint.data.session.SessionEntity
import io.github.dl4p1n.waypoint.data.sync.RoomSyncStore
import io.github.dl4p1n.waypoint.data.sync.SyncClockEntity
import io.github.dl4p1n.waypoint.data.sync.SyncTriggers
import io.github.dl4p1n.waypoint.data.sync.SyncFieldEntity
import io.github.dl4p1n.waypoint.data.sync.SyncHeldEntity
import io.github.dl4p1n.waypoint.data.sync.SyncRowEntity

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
      SessionEntity::class,
      SavedSpotEntity::class,
      ReminderCardEntity::class,
      AfterThisEntity::class,
      ListEntity::class,
      ListEntryEntity::class,
      TodoFilterEntity::class,
      NoteEntity::class,
      NoteFolderEntity::class,
      CalendarEntity::class,
      CalendarReadEntity::class,
      OccurrenceEntity::class,
      RegularEntryEntity::class,
      SyncClockEntity::class,
      SyncRowEntity::class,
      SyncFieldEntity::class,
      SyncHeldEntity::class,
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

  /** The History page's reads, beside the history() writes. */
  abstract fun historyPage(): HistoryPageDao

  abstract fun sessions(): SessionDao

  abstract fun savedSpots(): SavedSpotDao

  abstract fun cards(): CardDao

  abstract fun lists(): ListDao

  abstract fun todoFilters(): TodoFilterDao

  abstract fun tombstones(): TombstoneDao

  abstract fun notes(): NoteDao

  abstract fun noteFolders(): NoteFolderDao

  /** Calendar links, how reading each went, and the occurrences read from them. */
  abstract fun calendars(): CalendarDao

  abstract fun regularSchedule(): RegularScheduleDao

  companion object {
    const val VERSION = 8
    const val FILE_NAME = "waypoint.db"

    fun open(context: Context): WaypointDatabase =
      Room.databaseBuilder(context.applicationContext, WaypointDatabase::class.java, FILE_NAME).setUp(context).build()

    /** A database that lives only in memory, for tests. It has the same triggers as the real one. */
    fun inMemory(context: Context): WaypointDatabase =
      Room.inMemoryDatabaseBuilder(context.applicationContext, WaypointDatabase::class.java).setUp(context).build()

    private fun Builder<WaypointDatabase>.setUp(context: Context): Builder<WaypointDatabase> =
      addMigrations(*Migrations.ALL).addCallback(
        object : Callback() {
          override fun onOpen(db: SupportSQLiteDatabase) {
            Sync.installTriggers(db)
            // The change log's triggers, made fresh from sync/schema.json, only once the phone has paired.
            if (RoomSyncStore.clock(db) != null) SyncTriggers.install(db, RoomSyncStore.schema(context))
          }
        }
      )
  }
}
