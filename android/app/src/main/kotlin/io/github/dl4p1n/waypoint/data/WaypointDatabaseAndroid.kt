package io.github.dl4p1n.waypoint.data

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import io.github.dl4p1n.waypoint.backup.Damage
import io.github.dl4p1n.waypoint.backup.DamagedData
import io.github.dl4p1n.waypoint.backup.DatabaseCopy
import io.github.dl4p1n.waypoint.backup.WaitingRestore
import io.github.dl4p1n.waypoint.backup.backupsFolder
import java.io.File
import java.time.LocalDateTime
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

/**
 * The app's database, in waypoint.db. Damage in it is handled by [KeepsDamagedData]; [onEmptied] hears when the app
 * has begun again empty because of it, on whichever thread met the damage.
 */
fun WaypointDatabase.Companion.open(context: Context, onEmptied: () -> Unit = {}): WaypointDatabase =
  waypointDatabaseBuilder(DatabasePlace(context)).setUp(context).openHelperFactory(KeepsDamagedData(context.applicationContext, onEmptied = onEmptied)).build()

/**
 * Opens the app's own database with Android's SQLite as usual, but never lets Android delete it without a copy.
 *
 * Left alone, Android deletes a database the moment one of its statements finds it damaged, and the app goes on with
 * a new, empty one: everything is gone, and nobody is told. Here, when damage is reported:
 *
 * 1. SQLite's own check is asked, through a connection that deletes nothing ([DatabaseCopy.damage]). A file it finds
 *    whole is left as it is. That is also what a late report finds, from a second thread that met the same damage
 *    after the first one's report was dealt with: the new database, which must not be deleted in its turn.
 * 2. The damaged file is kept in the backups folder, with its write-ahead log ([DamagedData.keepOnce]): once, however
 *    many reports there are, and never over an earlier one.
 * 3. Only then does Android's own handling run, which deletes the file, and [onEmptied] is told, so the user hears
 *    of it ([DamagedData.emptied]).
 *
 * When the damaged file can't be kept (the phone is full, say), it is left where it is: the only copy is never
 * deleted. The statement that met the damage fails, and so will others, until a restore replaces the file
 * (Settings, Restore a backup), which keeps it or stops.
 *
 * Android also deletes a database whose opening fails twice with any SQLite error in the app's own set-up, damaged
 * or not: a full phone is enough. So such an error is passed on as another kind, and the file stays.
 *
 * Only for the app's own database: the copies a backup or a restore works on are opened the usual way.
 */
class KeepsDamagedData(
  private val context: Context,
  private val folder: File = backupsFolder(context),
  private val now: () -> LocalDateTime = LocalDateTime::now,
  private val onEmptied: () -> Unit = {},
) : SupportSQLiteOpenHelper.Factory {
  override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
    FrameworkSQLiteOpenHelperFactory()
      .create(
        SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
          .name(configuration.name)
          .callback(Guarded(configuration.callback))
          .noBackupDirectory(configuration.useNoBackupDirectory)
          .allowDataLossOnRecovery(configuration.allowDataLossOnRecovery)
          .build()
      )

  private inner class Guarded(private val inner: SupportSQLiteOpenHelper.Callback) : SupportSQLiteOpenHelper.Callback(inner.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = inner.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = inner.onCreate(db)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onUpgrade(db, oldVersion, newVersion)

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = inner.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) =
      try {
        inner.onOpen(db)
      } catch (e: SQLiteException) {
        throw IllegalStateException("Waypoint's data couldn't be opened", e)
      }

    override fun onCorruption(db: SupportSQLiteDatabase) {
      val live = db.path?.takeIf { it.isNotBlank() && it != ":memory:" }?.let(::File) ?: return inner.onCorruption(db)
      // One report at a time: the others then find the file gone, or the new one whole.
      synchronized(DamagedData) {
        if (DatabaseCopy.damage(live) == Damage.NONE) return
        if (!DamagedData.keepOnce(folder, live, now())) return
        // A restore that waits for the next start already brings everything back, and has said so.
        if (!WaitingRestore.file(context, live).exists()) DamagedData.emptied(context.noBackupFilesDir, now())
        inner.onCorruption(db)
      }
      runCatching(onEmptied)
    }
  }
}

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
