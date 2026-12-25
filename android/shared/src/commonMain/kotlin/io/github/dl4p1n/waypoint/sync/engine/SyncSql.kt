package io.github.dl4p1n.waypoint.sync.engine

import androidx.room.PooledConnection
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement

/**
 * Plain SQL on one open connection, inside the caller's transaction: Room's pooled connection on the phone
 * ([PooledSql]), or a bare androidx.sqlite connection ([ConnectionSql]). Sync's bookkeeping (the clock, the change
 * log's triggers, the codec's reads and writes) runs through it, the same on Android and the iPhone.
 */
interface SyncSql {
  /** Prepares [sql], hands the statement to [block], and closes it. */
  suspend fun <R> prepared(sql: String, block: (SQLiteStatement) -> R): R
}

/** [SyncSql] on Room's connection, as useWriterConnection and its transactions hand it out. */
class PooledSql(private val connection: PooledConnection) : SyncSql {
  override suspend fun <R> prepared(sql: String, block: (SQLiteStatement) -> R): R = connection.usePrepared(sql, block)
}

/** [SyncSql] on a bare androidx.sqlite connection. */
class ConnectionSql(private val connection: SQLiteConnection) : SyncSql {
  override suspend fun <R> prepared(sql: String, block: (SQLiteStatement) -> R): R = connection.prepare(sql).use(block)
}

/** Runs one statement with [args] bound in order. */
suspend fun SyncSql.exec(sql: String, vararg args: Any?) {
  prepared(sql) { s ->
    bindAll(s, args.asList())
    s.step()
  }
}

/** Every row [sql] gives, each as its columns by name. */
suspend fun SyncSql.rows(sql: String, vararg args: Any?): List<Map<String, Any?>> =
  prepared(sql) { s ->
    bindAll(s, args.asList())
    buildList { while (s.step()) add(rowOf(s)) }
  }

/** The first column of the first row, as text, or null when there's no row or it's null. */
suspend fun SyncSql.text(sql: String, vararg args: Any?): String? =
  prepared(sql) { s ->
    bindAll(s, args.asList())
    if (s.step() && !s.isNull(0)) s.getText(0) else null
  }

internal fun bindAll(s: SQLiteStatement, args: List<Any?>) {
  for ((i, v) in args.withIndex()) {
    val at = i + 1
    when (v) {
      null -> s.bindNull(at)
      is Long -> s.bindLong(at, v)
      is Int -> s.bindLong(at, v.toLong())
      is Short -> s.bindLong(at, v.toLong())
      is Boolean -> s.bindLong(at, if (v) 1L else 0L)
      is Double -> s.bindDouble(at, v)
      is Float -> s.bindDouble(at, v.toDouble())
      is ByteArray -> s.bindBlob(at, v)
      else -> s.bindText(at, v.toString())
    }
  }
}

internal fun rowOf(s: SQLiteStatement): Map<String, Any?> {
  val out = LinkedHashMap<String, Any?>()
  for (i in 0 until s.getColumnCount()) {
    out[s.getColumnName(i)] =
      when (s.getColumnType(i)) {
        SQLITE_DATA_NULL -> null
        SQLITE_DATA_INTEGER -> s.getLong(i)
        SQLITE_DATA_FLOAT -> s.getDouble(i)
        SQLITE_DATA_BLOB -> s.getBlob(i)
        else -> s.getText(i)
      }
  }
  return out
}

/**
 * The SQLite result code a failed statement gave (19 for a constraint, 20 for a datatype mismatch), from the
 * exception androidx.sqlite throws (on Android, the platform's SQLException), or null when [e] isn't one. Extended codes come back as their primary code.
 */
fun sqliteCode(e: Throwable): Int? {
  if (e !is SQLiteException) return null
  val message = e.message.orEmpty()
  // The bundled driver says "Error code: 19", Android's own SQLite "(code 2067 SQLITE_CONSTRAINT_UNIQUE)".
  Regex("""[Ee]rror [Cc]ode:? (\d+)|\(code (\d+)""").find(message)?.groupValues?.drop(1)?.firstNotNullOfOrNull { it.toIntOrNull() }?.let { return it and 0xff }
  return when {
    "constraint" in message.lowercase() -> 19
    "mismatch" in message.lowercase() -> 20
    else -> null
  }
}

/** The sync codec's view of the database: plain SQL on the open connection, inside the caller's transaction. */
class SqlitePhoneDb(private val sql: SyncSql) : PhoneDb {
  private val columnCache = HashMap<String, List<PhoneColumn>>()

  override suspend fun select(table: String, where: Map<String, Any?>): List<Map<String, Any?>> {
    val (clause, args) = where(where)
    return sql.rows("SELECT * FROM `$table`$clause", *args.toTypedArray())
  }

  override suspend fun insert(table: String, values: Map<String, Any?>): Long {
    write("INSERT", table, values)
    return sql.prepared("SELECT last_insert_rowid()") { s -> s.step(); s.getLong(0) }
  }

  override suspend fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>) {
    if (values.isEmpty()) return
    val (clause, args) = where(where)
    val set = values.keys.joinToString(", ") { "`$it` = ?" }
    sql.exec("UPDATE `$table` SET $set$clause", *(values.values.toList() + args).toTypedArray())
  }

  override suspend fun delete(table: String, where: Map<String, Any?>) {
    val (clause, args) = where(where)
    sql.exec("DELETE FROM `$table`$clause", *args.toTypedArray())
  }

  override suspend fun replace(table: String, values: Map<String, Any?>) = write("INSERT OR REPLACE", table, values)

  override suspend fun savepoint(block: suspend () -> Unit) {
    sql.exec("SAVEPOINT sync_record")
    try {
      block()
    } catch (e: Throwable) {
      sql.exec("ROLLBACK TO sync_record")
      sql.exec("RELEASE sync_record")
      throw e
    }
    sql.exec("RELEASE sync_record")
  }

  override suspend fun columns(table: String): List<PhoneColumn> =
    columnCache.getOrPut(table) {
      sql.rows("PRAGMA table_info(`$table`)").map { c ->
        PhoneColumn(c["name"] as String, (c["type"] as String?).orEmpty(), (c["notnull"] as Long?) == 1L, c["dflt_value"]?.toString())
      }
    }

  override suspend fun query(sql: String, vararg args: Any?): List<Map<String, Any?>> = this.sql.rows(sql, *args)

  private suspend fun write(verb: String, table: String, values: Map<String, Any?>) {
    if (values.isEmpty()) {
      sql.exec("$verb INTO `$table` DEFAULT VALUES")
      return
    }
    val names = values.keys.joinToString(", ") { "`$it`" }
    val marks = values.keys.joinToString(", ") { "?" }
    sql.exec("$verb INTO `$table` ($names) VALUES ($marks)", *values.values.toTypedArray())
  }

  private fun where(where: Map<String, Any?>): Pair<String, List<Any?>> {
    if (where.isEmpty()) return "" to emptyList()
    val args = ArrayList<Any?>()
    val parts =
      where.map { (c, v) ->
        if (v == null) "`$c` IS NULL"
        else {
          args += v
          "`$c` = ?"
        }
      }
    return " WHERE " + parts.joinToString(" AND ") to args
  }
}
