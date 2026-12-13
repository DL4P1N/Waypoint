package io.github.dl4p1n.waypoint.data

import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Where a phone keeps its database: on Android the app's Context, which knows the app's databases folder; on the
 * iPhone a folder, the app's Documents unless a test gives another.
 */
expect class DatabasePlace

/**
 * The builder for the database file, [WaypointDatabase.FILE_NAME] in [place]. Each phone adds what it needs before
 * build(): Android its migrations and its triggers (it keeps its own SQLite, as before); the iPhone gets SQLite
 * bundled with the app and the sync triggers already.
 */
expect fun waypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase>

/** A database that lives only in memory, for tests. */
expect fun inMemoryWaypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase>

/**
 * Puts the sync triggers ([Sync.installTriggers]) in place each time the database opens, for a phone that opens it
 * through a driver. Android's app does the same in its own callback on SupportSQLite.
 */
internal fun RoomDatabase.Builder<WaypointDatabase>.withSyncTriggers(): RoomDatabase.Builder<WaypointDatabase> =
  addCallback(
    object : RoomDatabase.Callback() {
      override fun onOpen(connection: SQLiteConnection) = Sync.installTriggers({ connection.execSQL(it) })
    }
  )
