package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase

actual class DatabasePlace(context: Context) {
  val context: Context = context.applicationContext
}

// No driver is set, so Android opens the file with its own SQLite through SupportSQLite, exactly as before the
// database moved to shared code: the app's migrations and callbacks work on SupportSQLiteDatabase.
actual fun waypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.databaseBuilder(place.context, WaypointDatabase::class.java, WaypointDatabase.FILE_NAME)

actual fun inMemoryWaypointDatabaseBuilder(place: DatabasePlace): RoomDatabase.Builder<WaypointDatabase> =
  Room.inMemoryDatabaseBuilder(place.context, WaypointDatabase::class.java)
