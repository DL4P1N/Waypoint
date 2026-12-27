package io.github.dl4p1n.waypoint.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.util.concurrent.Executor
import io.github.dl4p1n.waypoint.data.sync.loadSyncSchema
import io.github.dl4p1n.waypoint.data.sync.withSyncSql
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncTriggers

/*
 * Opening the database on Android. The database itself (WaypointDatabase, its entities and DAOs) is shared code, so
 * the iPhone keeps the very same tables. Android opens the same file as always, waypoint.db, with its own SQLite,
 * and brings it up to date with the migrations in Migrations.kt.
 */

/** The app's database, in waypoint.db. */
fun WaypointDatabase.Companion.open(context: Context): WaypointDatabase = waypointDatabaseBuilder(DatabasePlace(context)).setUp(context).build()

/**
 * A database set up as the app's own, in another [file]: the new one a restore over damaged data is made ready in
 * (the shared StagedRestore), which takes the app's place at the next start.
 */
fun WaypointDatabase.Companion.openAt(context: Context, file: File): WaypointDatabase =
  Room.databaseBuilder(context.applicationContext, WaypointDatabase::class.java, file.absolutePath).setUp(context).build()

/**
 * A database that lives only in memory, for tests. It has the same triggers as the real one. [queries], when given,
 * runs its queries and transactions, so a test can wait until the database has nothing left to do.
 */
fun WaypointDatabase.Companion.inMemory(context: Context, queries: Executor? = null): WaypointDatabase =
  inMemoryWaypointDatabaseBuilder(DatabasePlace(context)).setUp(context).apply { if (queries != null) setQueryExecutor(queries) }.build()

private fun RoomDatabase.Builder<WaypointDatabase>.setUp(context: Context): RoomDatabase.Builder<WaypointDatabase> =
  addMigrations(*Migrations.ALL).addCallback(
    object : RoomDatabase.Callback() {
      override fun onOpen(db: SupportSQLiteDatabase) {
        Sync.installTriggers(db)
        // The change log's triggers, made fresh from sync/schema.json, only once the phone has paired.
        db.withSyncSql { sql -> if (RoomSyncStore.clock(sql) != null) SyncTriggers.install(sql, loadSyncSchema(context)) }
      }
    }
  )

/** [Sync.installTriggers] on Android's own SQLite. */
fun Sync.installTriggers(db: SupportSQLiteDatabase, tables: List<String> = Sync.TABLES) = installTriggers(db::execSQL, tables)
