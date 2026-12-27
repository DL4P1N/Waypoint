package io.github.dl4p1n.waypoint.backup

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Migrations
import io.github.dl4p1n.waypoint.data.KeepsDamagedData
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.installTriggers

/**
 * A test database in a file of its own, set up as the app's is, since a backup copies a file. Starts empty, unless
 * [startEmpty] is off, which opens the file as it was left, as the app's next start does. [damage], when given, deals
 * with damage as the app's own database does; without it Android deletes a damaged file, as it always has.
 */
object FileDatabase {
  fun open(context: Context, name: String, startEmpty: Boolean = true, damage: KeepsDamagedData? = null): WaypointDatabase {
    if (startEmpty) context.deleteDatabase(name)
    return Room.databaseBuilder(context, WaypointDatabase::class.java, name)
      .apply { if (damage != null) openHelperFactory(damage) }
      .addMigrations(*Migrations.ALL)
      .addCallback(
        object : RoomDatabase.Callback() {
          override fun onOpen(db: SupportSQLiteDatabase) = Sync.installTriggers(db)
        }
      )
      .build()
  }
}
