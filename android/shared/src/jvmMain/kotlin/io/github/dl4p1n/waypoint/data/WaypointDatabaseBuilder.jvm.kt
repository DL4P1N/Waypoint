package io.github.dl4p1n.waypoint.data

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

/** A folder for the database. The JVM is only for the shared tests, which give a temporary one. */
actual class DatabasePlace(val folder: String)

actual fun waypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.databaseBuilder<WaypointDatabase>(name = File(place.folder, WaypointDatabase.FILE_NAME).path).withSqliteBundled()

actual fun inMemoryWaypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.inMemoryDatabaseBuilder<WaypointDatabase>().withSqliteBundled()

/** As the iPhone opens it: SQLite built into the app, queries off the main thread, the shared migrations, and the sync triggers. */
private fun RoomDatabase.Builder<WaypointDatabase>.withSqliteBundled(): RoomDatabase.Builder<WaypointDatabase> =
  setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).withSharedMigrations().withSyncTriggers()
