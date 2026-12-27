package io.github.dl4p1n.waypoint.backup

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.data.sync.withSyncSql
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncRestore
import java.io.File
import java.time.Instant

/** What a backup file says about itself, read before anything is changed. */
sealed interface BackupCheck {
  /** A backup the phone can restore. [madeAt] is when it was made, if it says. */
  data class Ok(val schemaVersion: Int, val madeAt: Instant?) : BackupCheck

  data class Problem(val message: String) : BackupCheck
}

/** What's wrong with the data a restore is about to replace, found before Room meets it ([DatabaseCopy.damage]). */
enum class Damage {
  /** Nothing found. */
  NONE,

  /** Every row can be read, so the usual copy can be made, but the file isn't whole (an index, say), so a write into it may fail. */
  WRITES,

  /** Rows can't be read, so the usual copy can't be made. */
  ROWS,
}

/**
 * The backup file itself: a plain SQLite database, a copy of the app's own, plus a `backup_info` table that says
 * what it is. See android/docs/backup-format.md.
 *
 * A copy is made row by row inside one transaction, so it is always one consistent moment even while reminders are
 * firing, and it works on every Android version the app runs on (VACUUM INTO needs Android 11).
 */
object DatabaseCopy {
  const val FORMAT = BackupFormat.FORMAT
  const val FORMAT_VERSION = BackupFormat.FORMAT_VERSION
  const val INFO_TABLE = BackupFormat.INFO_TABLE

  /**
   * The tables a restore replaces, in order: the tombstones, then every table that syncs, then the ones kept on the
   * phone only (such as the reminder cards that are up), since those point at the restored rows by their ids. Room's
   * own record of the schema stays as it is. This is every table the app has, as on the PC, where a restore puts the
   * whole file back.
   */
  fun restoredTables(tables: Collection<String>): List<String> = BackupFormat.restoredTables(tables)

  /**
   * Writes a copy of [live] to [target]. It's written to a partial file first and renamed at the end, so a copy cut
   * short never looks like a finished backup.
   */
  fun write(live: WaypointDatabase, target: File, madeAt: Instant, appVersion: String) {
    val partial = File(target.path + ".partial")
    deleteWithJournal(partial)
    try {
      val copy = SQLiteDatabase.openOrCreateDatabase(partial, null)
      try {
        copy.beginTransaction()
        try {
          live.runInTransaction(Runnable {
            val source = live.openHelper.writableDatabase
            val schema = schema(source)
            for ((_, sql) in schema.filter { it.first == "table" }) copy.execSQL(sql)
            for (table in schema.filter { it.first == "table" }.map { tableName(it.second) }) {
              eachRow(source.query("SELECT * FROM `$table`")) { copy.insertOrThrow("`$table`", null, it) }
            }
            for ((_, sql) in schema.filter { it.first == "index" }) copy.execSQL(sql)
            // Preferences that never leave this device (sync's never_keys) stay out of the file.
            if (schema.any { it.first == "table" && tableName(it.second) == "preferences" }) copy.execSQL(BackupFormat.DROP_NEVER_KEPT_SQL)
          })
          copy.execSQL("CREATE TABLE `$INFO_TABLE` (`key` TEXT PRIMARY KEY NOT NULL, `value` TEXT NOT NULL)")
          val info =
            mapOf(
              "format" to FORMAT,
              "format_version" to FORMAT_VERSION.toString(),
              "made_by" to "android",
              "app_version" to appVersion,
              "schema_version" to WaypointDatabase.VERSION.toString(),
              "made_at" to madeAt.toString(),
            )
          for ((key, value) in info) copy.insertOrThrow(INFO_TABLE, null, ContentValues().apply { put("key", key); put("value", value) })
          copy.setTransactionSuccessful()
        } finally {
          copy.endTransaction()
        }
        copy.version = WaypointDatabase.VERSION
        // Android opens new files in WAL mode. A backup is one file on its own, so it goes back to a plain journal,
        // and any SQLite tool can read it even from a folder it can't write to.
        copy.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
      } finally {
        copy.close()
      }
      deleteWithJournal(target)
      check(partial.renameTo(target)) { "Couldn't name the copy" }
    } finally {
      deleteWithJournal(partial)
    }
  }

  /** Says whether [file] can be restored, without changing it. */
  fun check(file: File): BackupCheck =
    try {
      SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        val integrity = db.rawQuery("PRAGMA integrity_check", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (integrity != "ok") return BackupCheck.Problem(BackupWords.DAMAGED)
        val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        val info =
          if (INFO_TABLE in tables) {
            db.rawQuery("SELECT `key`, `value` FROM `$INFO_TABLE`", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
          } else {
            emptyMap()
          }
        checkTables(tables, info, db.version)
      }
    } catch (_: SQLiteException) {
      BackupCheck.Problem(BackupWords.NOT_A_BACKUP)
    }

  /** The rules [check] applies, apart from reading the file. */
  internal fun checkTables(tables: Set<String>, info: Map<String, String>, version: Int): BackupCheck =
    when (val verdict = BackupFormat.checkTables(tables, info, version)) {
      is BackupVerdict.Ok -> BackupCheck.Ok(verdict.schemaVersion, verdict.madeAt?.let { runCatching { Instant.parse(it) }.getOrNull() })
      is BackupVerdict.Problem -> BackupCheck.Problem(verdict.message)
    }

  /**
   * Replaces the data in [live] with the rows of [backup], which must already be at the app's own schema version, in
   * one transaction: anything that fails leaves everything as it was. Each row keeps its uid and changed_at. Rows that
   * aren't in the backup leave tombstones, as any delete does, and the backup's own tombstones come back with it.
   * Tombstones go first, so the ones the deletes leave for rows that are going stay. [syncDevice] is the id this phone
   * is paired under, or null when it isn't paired: then nothing is stamped, and the newer change wins when it pairs.
   */
  fun replace(live: WaypointDatabase, backup: SupportSQLiteDatabase, syncSchema: SyncSchema? = null, nowMs: Long = System.currentTimeMillis(), syncDevice: String? = null) =
    fill(live, backup, syncSchema, nowMs) { target -> target.withSyncSql { SyncRestore.before(it, syncDevice) } }

  /**
   * The same into a [live] that isn't the data being replaced: a new database made for a restore over damaged data
   * (the shared StagedRestore). [syncBefore] gives what sync knew in the data being replaced.
   */
  fun fill(live: WaypointDatabase, backup: SupportSQLiteDatabase, syncSchema: SyncSchema?, nowMs: Long, syncBefore: (SupportSQLiteDatabase) -> SyncRestore.Before?) {
    live.runInTransaction(Runnable {
      val target = live.openHelper.writableDatabase
      val syncBefore = syncBefore(target)
      val backupTables = tables(backup)
      for (table in restoredTables(tables(target))) {
        target.execSQL("DELETE FROM `$table`")
        if (table in backupTables) copyRows(backup, target, table)
      }
      // Preferences that never leave a device (sync's never_keys) never come in with a backup.
      if ("preferences" in backupTables) target.execSQL(BackupFormat.DROP_NEVER_KEPT_SQL)
      // docs/design/sync-design.md 2.9: what the backup holds wins on every device, and what it doesn't have is deleted.
      if (syncSchema != null) target.withSyncSql { SyncRestore.after(it, syncSchema, syncBefore, nowMs) }
    })
  }

  /**
   * Android's own answer to a damaged database is to delete its file, the moment any statement finds the damage. A
   * connection opened with this leaves the file alone, and the statement only fails.
   */
  private val LEAVE_IT = DatabaseErrorHandler { }

  /**
   * Whether the database in [file] is damaged, found the way a copy would find it (by reading every row) and then by
   * SQLite's own check, through a connection of its own that never deletes the file. Room's connection would: a restore
   * that met the damage there would lose the damaged data and have nothing left to keep. Anything else that goes
   * wrong here (the file is busy, say) counts as nothing found, and the restore goes the usual way.
   */
  fun damage(file: File): Damage {
    if (!file.exists()) return Damage.NONE
    try {
      SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, LEAVE_IT).use { db ->
        try {
          val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
          for (table in tables) db.rawQuery("SELECT * FROM `$table`", null).use { c -> while (c.moveToNext()) Unit }
        } catch (_: SQLiteDatabaseCorruptException) {
          return Damage.ROWS
        }
        return try {
          val integrity = db.rawQuery("PRAGMA integrity_check", null).use { if (it.moveToFirst()) it.getString(0) else null }
          if (integrity == "ok") Damage.NONE else Damage.WRITES
        } catch (_: SQLiteDatabaseCorruptException) {
          Damage.WRITES
        }
      }
    } catch (_: SQLiteDatabaseCorruptException) {
      // It doesn't even open: not a database any more.
      return Damage.ROWS
    } catch (_: SQLiteException) {
      return Damage.NONE
    }
  }

  /**
   * What sync knew in the damaged database in [file], as far as it can be read, by the PC's rule
   * ([SyncRestore.beforeFromDamaged]): what was read up to the damage is kept, and what's missed is only not sent as
   * deleted. Read through a connection of its own, which leaves the file as it is.
   */
  fun syncBeforeDamaged(file: File, device: String?): SyncRestore.Before? {
    if (device == null) return null
    var clock: RoomSyncStore.Clock? = null
    var clockRead = false
    val logged = ArrayList<SyncRestore.Logged>()
    try {
      SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, LEAVE_IT).use { db ->
        try {
          db.rawQuery("SELECT device, wall, counter, seq, epoch FROM sync_clock WHERE id = 1", null).use { c ->
            if (c.moveToFirst()) clock = RoomSyncStore.Clock(c.getString(0), c.getLong(1), c.getInt(2), c.getLong(3), c.getString(4))
          }
          clockRead = true
        } catch (_: SQLiteDatabaseCorruptException) {
          // The id this phone is paired under stands in.
        }
        try {
          db.rawQuery("SELECT table_name, uid, born, hlc, gone FROM sync_rows", null).use { c ->
            while (c.moveToNext()) logged += SyncRestore.Logged(c.getString(0), c.getString(1), c.getString(2), c.getString(3), if (c.isNull(4)) null else c.getString(4))
          }
        } catch (_: SQLiteDatabaseCorruptException) {
          // What was read up to the damage is kept.
        }
      }
    } catch (_: SQLiteDatabaseCorruptException) {
      // Nothing of it can be read.
    }
    return SyncRestore.beforeFromDamaged(device, clock, clockRead, logged)
  }

  /**
   * Makes the database in [file] one file on its own, with nothing left in a log beside it, and checks it's whole
   * ([whole]). Throws when it isn't.
   */
  fun seal(file: File) {
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE, LEAVE_IT).use { db ->
      db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
      val mode = db.rawQuery("PRAGMA journal_mode = DELETE", null).use { if (it.moveToFirst()) it.getString(0) else null }
      check(mode.equals("delete", ignoreCase = true)) { "The restored data is still in its log" }
    }
    check(whole(file)) { "The restored data didn't come out whole" }
  }

  /**
   * Whether [file] is a whole database the app can open, read without changing or deleting it. One made by the app
   * before an update is still taken: the app brings it up to date when it opens it, as it would its own.
   */
  fun whole(file: File): Boolean =
    try {
      SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, LEAVE_IT).use { db ->
        val integrity = db.rawQuery("PRAGMA integrity_check", null).use { if (it.moveToFirst()) it.getString(0) else null }
        integrity == "ok" && db.version in 1..WaypointDatabase.VERSION
      }
    } catch (_: SQLiteException) {
      false
    }

  private fun tables(db: SupportSQLiteDatabase): Set<String> = schema(db).filter { it.first == "table" }.map { tableName(it.second) }.toSet()

  private fun copyRows(from: SupportSQLiteDatabase, to: SupportSQLiteDatabase, table: String) {
    val columns = columns(to, table)
    eachRow(from.query("SELECT * FROM `$table`")) { row ->
      row.keySet().filter { it !in columns }.forEach(row::remove)
      to.insert("`$table`", SQLiteDatabase.CONFLICT_ABORT, row)
    }
  }

  /** The (type, sql) of every table and index that holds the user's data or Room's own record of the schema. */
  private fun schema(db: SupportSQLiteDatabase): List<Pair<String, String>> =
    db.query(
        """
        SELECT type, sql FROM sqlite_master
        WHERE type IN ('table', 'index') AND sql IS NOT NULL
          AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_table_modification_log', '$INFO_TABLE')
        ORDER BY type DESC, rowid
        """
      )
      .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }

  /** The table's name from its CREATE TABLE line, as Room writes it: CREATE TABLE `items` (...) or CREATE TABLE IF NOT EXISTS `items`. */
  internal fun tableName(createSql: String): String = BackupFormat.tableName(createSql)

  private fun columns(db: SupportSQLiteDatabase, table: String): Set<String> =
    db.query("PRAGMA table_info(`$table`)").use { c -> buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }

  private inline fun eachRow(cursor: Cursor, each: (ContentValues) -> Unit) {
    cursor.use { c ->
      while (c.moveToNext()) {
        val row = ContentValues(c.columnCount)
        for (i in 0 until c.columnCount) {
          val name = c.getColumnName(i)
          when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> row.putNull(name)
            Cursor.FIELD_TYPE_INTEGER -> row.put(name, c.getLong(i))
            Cursor.FIELD_TYPE_FLOAT -> row.put(name, c.getDouble(i))
            Cursor.FIELD_TYPE_BLOB -> row.put(name, c.getBlob(i))
            else -> row.put(name, c.getString(i))
          }
        }
        each(row)
      }
    }
  }

  fun deleteWithJournal(file: File) {
    for (suffix in listOf("", "-journal", "-wal", "-shm")) File(file.path + suffix).delete()
  }
}
