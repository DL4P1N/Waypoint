package io.github.dl4p1n.waypoint.backup

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Migrations
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.installTriggers

/** A test database in a file of its own, set up as the app's is, since a backup copies a file. Starts empty. */
object FileDatabase {
  fun open(context: Context, name: String): WaypointDatabase {
    context.deleteDatabase(name)
    return Room.databaseBuilder(context, WaypointDatabase::class.java, name)
      .addMigrations(*Migrations.ALL)
      .addCallback(
        object : RoomDatabase.Callback() {
          override fun onOpen(db: SupportSQLiteDatabase) = Sync.installTriggers(db)
        }
      )
      .build()
  }
}
