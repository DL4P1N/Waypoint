package io.github.dl4p1n.waypoint.backup

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.data.sync.withSyncSql
import io.github.dl4p1n.waypoint.sync.engine.SyncRestore
import java.io.File
import java.time.Instant

/** What a backup file says about itself, read before anything is changed. */
sealed interface BackupCheck {
  /** A backup the phone can restore. [madeAt] is when it was made, if it says. */
  data class Ok(val schemaVersion: Int, val madeAt: Instant?) : BackupCheck

  data class Problem(val message: String) : BackupCheck
}

/**
 * The backup file itself: a plain SQLite database, a copy of the app's own, plus a `backup_info` table that says
 * what it is. See android/docs/backup-format.md.
 *
 * A copy is made row by row inside one transaction, so it is always one consistent moment even while reminders are
 * firing, and it works on every Android version the app runs on (VACUUM INTO needs Android 11).
 */
object DatabaseCopy {
  const val FORMAT = "waypoint-backup"
  const val FORMAT_VERSION = 1
  const val INFO_TABLE = "backup_info"

  /**
   * The tables a restore replaces, in order: the tombstones, then every table that syncs, then the ones kept on the
   * phone only (such as the reminder cards that are up), since those point at the restored rows by their ids. Room's
   * own record of the schema stays as it is. This is every table the app has, as on the PC, where a restore puts the
   * whole file back.
   */
  fun restoredTables(tables: Collection<String>): List<String> {
    // Sync's bookkeeping goes first: with sync_clock empty, the sync triggers log nothing while the rows go back.
    val bookkeeping = Sync.BOOKKEEPING.filter { it in tables }
    val synced = Sync.TABLES.filter { it in tables }
    val phoneOnly = tables.filter { it != TOMBSTONES && it != ROOM_MASTER && it !in Sync.TABLES && it !in Sync.BOOKKEEPING }.sorted()
    return bookkeeping + listOfNotNull(TOMBSTONES.takeIf { it in tables }) + synced + phoneOnly
  }

  private const val TOMBSTONES = "tombstones"
  private const val ROOM_MASTER = "room_master_table"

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
  internal fun checkTables(tables: Set<String>, info: Map<String, String>, version: Int): BackupCheck {
    // The PC's database has its captures table; the phone's never has.
    if ("captures" in tables) return BackupCheck.Problem(BackupWords.FROM_THE_PC)
    val ours = info["format"] == FORMAT || "room_master_table" in tables
    if (!ours || "items" !in tables || "item_history" !in tables || version < 1) return BackupCheck.Problem(BackupWords.NOT_A_BACKUP)
    val formatVersion = info["format_version"]?.toIntOrNull() ?: FORMAT_VERSION
    if (version > WaypointDatabase.VERSION || formatVersion > FORMAT_VERSION) return BackupCheck.Problem(BackupWords.NEWER)
    val madeAt = info["made_at"]?.let { runCatching { Instant.parse(it) }.getOrNull() }
    return BackupCheck.Ok(version, madeAt)
  }

  /**
   * Replaces the data in [live] with the rows of [backup], which must already be at the app's own schema version, in
   * one transaction: anything that fails leaves everything as it was. Each row keeps its uid and changed_at. Rows that
   * aren't in the backup leave tombstones, as any delete does, and the backup's own tombstones come back with it.
   * Tombstones go first, so the ones the deletes leave for rows that are going stay.
   */
  fun replace(live: WaypointDatabase, backup: SupportSQLiteDatabase, syncSchema: SyncSchema? = null, nowMs: Long = System.currentTimeMillis()) {
    live.runInTransaction(Runnable {
      val target = live.openHelper.writableDatabase
      val syncBefore = target.withSyncSql { SyncRestore.before(it) }
      val backupTables = tables(backup)
      for (table in restoredTables(tables(target))) {
        target.execSQL("DELETE FROM `$table`")
        if (table in backupTables) copyRows(backup, target, table)
      }
      // docs/sync-design.md 2.9: what the backup holds wins on every device, and what it doesn't have is deleted.
      if (syncSchema != null) target.withSyncSql { SyncRestore.after(it, syncSchema, syncBefore, nowMs) }
    })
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
  internal fun tableName(createSql: String): String =
    Regex("""CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[`"\[]?([^`"\]\s(]+)""", RegexOption.IGNORE_CASE).find(createSql)?.groupValues?.get(1)
      ?: error("Can't read a table name")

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
