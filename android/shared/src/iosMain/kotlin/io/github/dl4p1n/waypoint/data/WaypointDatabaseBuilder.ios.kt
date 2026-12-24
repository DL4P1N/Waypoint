package io.github.dl4p1n.waypoint.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSHomeDirectory

/** A folder for the database: the app's Documents folder, or one a test gives. */
actual class DatabasePlace(val folder: String = NSHomeDirectory() + "/Documents")

actual fun waypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.databaseBuilder<WaypointDatabase>(name = place.folder + "/" + WaypointDatabase.FILE_NAME).withSqliteBundled()

actual fun inMemoryWaypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.inMemoryDatabaseBuilder<WaypointDatabase>().withSqliteBundled()

/**
 * SQLite built into the app, queries off the main thread, the migrations since the database became shared (the only
 * ones an iPhone ever needs), and the sync triggers.
 */
private fun RoomDatabase.Builder<WaypointDatabase>.withSqliteBundled(): RoomDatabase.Builder<WaypointDatabase> =
  setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).withSharedMigrations().withSyncTriggers()
