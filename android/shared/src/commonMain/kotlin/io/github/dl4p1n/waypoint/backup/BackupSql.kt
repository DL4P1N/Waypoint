package io.github.dl4p1n.waypoint.backup

import androidx.room.migration.Migration
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.engine.SyncRestore
import io.github.dl4p1n.waypoint.sync.engine.SyncSql
import io.github.dl4p1n.waypoint.sync.engine.exec
import io.github.dl4p1n.waypoint.sync.engine.rows

/**
 * The backup file's SQL on androidx.sqlite, for a phone that opens SQLite through a driver (the iPhone; the shared JVM
 * tests). It writes and reads exactly the file Android's DatabaseCopy does (android/docs/backup-format.md), so a
 * backup moves between the two phones.
 */
object BackupSql {
  /**
   * Copies every table and index of [source] into [copy], an empty database file, row by row in one transaction, then
   * adds `backup_info` from [info] and sets `user_version`. The caller holds a read transaction on [source], so the
   * copy is one consistent moment. Triggers aren't copied: each app puts its own in place when it opens a database.
   * The preferences that never leave a device ([BackupFormat.NEVER_KEPT_UIDS]) are left out.
   */
  suspend fun write(source: SyncSql, copy: SQLiteConnection, info: Map<String, String>, version: Int = WaypointDatabase.VERSION) {
    val schema = schema(source)
    val tables = schema.filter { it.first == "table" }
    copy.execSQL("BEGIN IMMEDIATE")
    try {
      for ((_, sql) in tables) copy.execSQL(sql)
      for (table in tables.map { BackupFormat.tableName(it.second) }) {
        source.prepared("SELECT * FROM `$table`") { from ->
          val columns = (0 until from.getColumnCount()).map { from.getColumnName(it) }
          val insert = "INSERT INTO `$table` (${columns.joinToString(", ") { "`$it`" }}) VALUES (${columns.joinToString(", ") { "?" }})"
          copy.prepare(insert).use { to ->
            while (from.step()) {
              to.reset()
              to.clearBindings()
              for (i in columns.indices) copyValue(from, i, to, i + 1)
              to.step()
            }
          }
        }
      }
      for ((_, sql) in schema.filter { it.first == "index" }) copy.execSQL(sql)
      if (tables.any { BackupFormat.tableName(it.second) == "preferences" }) copy.execSQL(BackupFormat.DROP_NEVER_KEPT_SQL)
      copy.execSQL("CREATE TABLE `${BackupFormat.INFO_TABLE}` (`key` TEXT PRIMARY KEY NOT NULL, `value` TEXT NOT NULL)")
      copy.prepare("INSERT INTO `${BackupFormat.INFO_TABLE}` (`key`, `value`) VALUES (?, ?)").use { s ->
        for ((key, value) in info) {
          s.reset()
          s.bindText(1, key)
          s.bindText(2, value)
          s.step()
        }
      }
      copy.execSQL("COMMIT")
    } catch (e: Throwable) {
      runCatching { copy.execSQL("ROLLBACK") }
      throw e
    }
    copy.execSQL("PRAGMA user_version = $version")
    // A backup is one file on its own, with a plain journal, so any SQLite tool can read it.
    copy.prepare("PRAGMA journal_mode = DELETE").use { it.step() }
  }

  /**
   * Says whether the database in [file] can be restored, without changing it. [oldest] is the oldest schema version
   * this phone can bring up to date ([BackupFormat.checkTables]).
   */
  fun check(file: SQLiteConnection, oldest: Int): BackupVerdict =
    try {
      val integrity = file.prepare("PRAGMA integrity_check").use { if (it.step()) it.getText(0) else null }
      if (integrity != "ok") {
        BackupVerdict.Problem(BackupWords.DAMAGED)
      } else {
        val tables = file.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").use { s -> buildSet { while (s.step()) add(s.getText(0)) } }
        val info =
          if (BackupFormat.INFO_TABLE in tables) {
            file.prepare("SELECT `key`, `value` FROM `${BackupFormat.INFO_TABLE}`").use { s -> buildMap { while (s.step()) put(s.getText(0), s.getText(1)) } }
          } else {
            emptyMap()
          }
        val version = file.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else 0 }
        BackupFormat.checkTables(tables, info, version, oldest)
      }
    } catch (_: Exception) {
      // Not SQLite at all ("file is not a database"), or cut short.
      BackupVerdict.Problem(BackupWords.NOT_A_BACKUP)
    }

  /**
   * The steps of [migrations] that take a file from schema version [from] up to [to], in order, or null when one is
   * missing. From each version the longest step that doesn't pass [to] is taken, as Room picks them.
   */
  fun steps(from: Int, migrations: List<Migration>, to: Int = WaypointDatabase.VERSION): List<Migration>? {
    val path = ArrayList<Migration>()
    var version = from
    while (version < to) {
      val step = migrations.filter { it.startVersion == version && it.endVersion > version && it.endVersion <= to }.maxByOrNull { it.endVersion } ?: return null
      path += step
      version = step.endVersion
    }
    return path
  }

  /**
   * Brings [file], a backup from an older app, up to schema version [to] with [migrations], so its rows fit the
   * tables they're restored into. Each step and its new `user_version` are one transaction. [file] must be a copy:
   * the backup the person picked is never changed. Throws when a step is missing or fails, with the file left at the
   * last version it reached.
   */
  fun bringUpToDate(file: SQLiteConnection, migrations: List<Migration>, to: Int = WaypointDatabase.VERSION) {
    val from = file.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else 0 }
    val path = steps(from, migrations, to) ?: error("No migration from version $from to $to")
    for (step in path) {
      file.execSQL("BEGIN IMMEDIATE")
      try {
        step.migrate(file)
        file.execSQL("PRAGMA user_version = ${step.endVersion}")
        file.execSQL("COMMIT")
      } catch (e: Throwable) {
        runCatching { file.execSQL("ROLLBACK") }
        throw e
      }
    }
  }

  /**
   * Replaces the data in [target] with the rows of [backup], which is at the app's own schema version, inside the
   * caller's write transaction: anything that fails leaves everything as it was. Each row keeps its id, uid and
   * changed_at. Rows that aren't in the backup leave tombstones, as any delete does, and the backup's own tombstones
   * come back with it. Then sync's restore rule (docs/design/sync-design.md 2.9): this phone keeps its sync identity, takes a
   * new epoch, and what the backup holds wins on every device, except a preference that doesn't sync, which it drops. The caller resets the peers' cursors once it's committed.
   * [syncDevice] is the id this phone is paired under, or null when it isn't paired: then nothing is stamped, and
   * the newer change wins when it pairs.
   */
  suspend fun replace(target: SyncSql, backup: SQLiteConnection, syncSchema: SyncSchema?, nowMs: Long, syncDevice: String?) =
    fill(target, backup, syncSchema, nowMs, SyncRestore.before(target, syncDevice))

  /**
   * The same into a [target] that isn't the data being replaced: a new database made for a restore over damaged data
   * ([StagedRestore]). [syncBefore] is what sync knew in the damaged one, as far as it could be read.
   */
  suspend fun fill(target: SyncSql, backup: SQLiteConnection, syncSchema: SyncSchema?, nowMs: Long, syncBefore: SyncRestore.Before?) {
    val backupTables = backup.prepare(SCHEMA_SQL).use { s -> buildList { while (s.step()) if (s.getText(0) == "table") add(BackupFormat.tableName(s.getText(1))) } }.toSet()
    val targetTables = schema(target).filter { it.first == "table" }.map { BackupFormat.tableName(it.second) }
    for (table in BackupFormat.restoredTables(targetTables)) {
      target.exec("DELETE FROM `$table`")
      if (table in backupTables) copyRows(backup, target, table)
    }
    if ("preferences" in targetTables) target.exec(BackupFormat.DROP_NEVER_KEPT_SQL)
    if (syncSchema != null) SyncRestore.after(target, syncSchema, syncBefore, nowMs)
  }

  /**
   * Whether [e] is SQLite saying the data it read is damaged: "database disk image is malformed" (11) or "file is not a
   * database" (26), the two the PC reads that way. Anything else, such as a full disk (13), isn't.
   */
  fun isDamage(e: Throwable): Boolean {
    var at: Throwable? = e
    repeat(8) {
      val error = at ?: return false
      if (error is SQLiteException) {
        val code = Regex("""Error code: (\d+)""").find(error.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        if (code != null && (code and 0xff) in DAMAGE_CODES) return true
      }
      at = error.cause
    }
    return false
  }

  private val DAMAGE_CODES = setOf(11, 26)

  private suspend fun copyRows(from: SQLiteConnection, to: SyncSql, table: String) {
    val columns = to.rows("PRAGMA table_info(`$table`)").map { it["name"] as String }.toSet()
    val rows =
      from.prepare("SELECT * FROM `$table`").use { s ->
        val names = (0 until s.getColumnCount()).map { s.getColumnName(it) }
        buildList { while (s.step()) add(names.indices.filter { names[it] in columns }.associate { names[it] to valueOf(s, it) }) }
      }
    for (row in rows) {
      if (row.isEmpty()) continue
      to.exec("INSERT INTO `$table` (${row.keys.joinToString(", ") { "`$it`" }}) VALUES (${row.keys.joinToString(", ") { "?" }})", *row.values.toTypedArray())
    }
  }

  /** The (type, sql) of every table and index that holds the user's data or Room's own record of the schema. */
  private suspend fun schema(db: SyncSql): List<Pair<String, String>> = db.rows(SCHEMA_SQL).map { it["type"] as String to it["sql"] as String }

  private val SCHEMA_SQL =
    """
    SELECT type, sql FROM sqlite_master
    WHERE type IN ('table', 'index') AND sql IS NOT NULL
      AND name NOT LIKE 'sqlite_%' AND name NOT IN (${BackupFormat.NOT_COPIED.joinToString(", ") { "'$it'" }})
    ORDER BY type DESC, rowid
    """
      .trimIndent()

  private fun valueOf(s: SQLiteStatement, i: Int): Any? =
    when (s.getColumnType(i)) {
      SQLITE_DATA_NULL -> null
      SQLITE_DATA_INTEGER -> s.getLong(i)
      SQLITE_DATA_FLOAT -> s.getDouble(i)
      SQLITE_DATA_BLOB -> s.getBlob(i)
      else -> s.getText(i)
    }

  private fun copyValue(from: SQLiteStatement, i: Int, to: SQLiteStatement, at: Int) {
    when (from.getColumnType(i)) {
      SQLITE_DATA_NULL -> to.bindNull(at)
      SQLITE_DATA_INTEGER -> to.bindLong(at, from.getLong(i))
      SQLITE_DATA_FLOAT -> to.bindDouble(at, from.getDouble(i))
      SQLITE_DATA_BLOB -> to.bindBlob(at, from.getBlob(i))
      else -> to.bindText(at, from.getText(i))
    }
  }
}
