package io.github.dl4p1n.waypoint.data.sync

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/** The sync codec's view of Room's database: plain SQL on the open connection, inside the caller's transaction. */
class RoomPhoneDb(private val db: SupportSQLiteDatabase) : PhoneDb {
  private val columnCache = HashMap<String, List<PhoneColumn>>()

  override fun select(table: String, where: Map<String, Any?>): List<Map<String, Any?>> {
    val (clause, args) = where(where)
    return db.query("SELECT * FROM `$table`$clause", args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
  }

  override fun insert(table: String, values: Map<String, Any?>): Long = db.insert(table, SQLiteDatabase.CONFLICT_ABORT, content(values))

  override fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>) {
    val (clause, args) = where(where)
    db.update(table, SQLiteDatabase.CONFLICT_ABORT, content(values), clause.removePrefix(" WHERE "), args)
  }

  override fun delete(table: String, where: Map<String, Any?>) {
    val (clause, args) = where(where)
    db.execSQL("DELETE FROM `$table`$clause", args)
  }

  override fun replace(table: String, values: Map<String, Any?>) {
    db.insert(table, SQLiteDatabase.CONFLICT_REPLACE, content(values))
  }

  override fun savepoint(block: () -> Unit) {
    db.execSQL("SAVEPOINT sync_record")
    try {
      block()
    } catch (e: Throwable) {
      db.execSQL("ROLLBACK TO sync_record")
      db.execSQL("RELEASE sync_record")
      throw e
    }
    db.execSQL("RELEASE sync_record")
  }

  override fun columns(table: String): List<PhoneColumn> =
    columnCache.getOrPut(table) {
      db.query("PRAGMA table_info(`$table`)").use { c ->
        buildList {
          while (c.moveToNext()) {
            add(
              PhoneColumn(
                c.getString(c.getColumnIndexOrThrow("name")),
                c.getString(c.getColumnIndexOrThrow("type")),
                c.getInt(c.getColumnIndexOrThrow("notnull")) == 1,
                c.getString(c.getColumnIndexOrThrow("dflt_value")),
              )
            )
          }
        }
      }
    }

  private fun where(where: Map<String, Any?>): Pair<String, Array<Any?>> {
    if (where.isEmpty()) return "" to emptyArray()
    val args = ArrayList<Any?>()
    val parts =
      where.map { (c, v) ->
        if (v == null) "`$c` IS NULL"
        else {
          args += v
          "`$c` = ?"
        }
      }
    return " WHERE " + parts.joinToString(" AND ") to args.toTypedArray()
  }

  private fun row(c: Cursor): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for (i in 0 until c.columnCount) {
      out[c.getColumnName(i)] =
        when (c.getType(i)) {
          Cursor.FIELD_TYPE_NULL -> null
          Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
          Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
          Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
          else -> c.getString(i)
        }
    }
    return out
  }

  private fun content(values: Map<String, Any?>) =
    ContentValues().apply {
      for ((k, v) in values) {
        when (v) {
          null -> putNull(k)
          is Long -> put(k, v)
          is Int -> put(k, v)
          is Double -> put(k, v)
          is Boolean -> put(k, if (v) 1 else 0)
          is ByteArray -> put(k, v)
          else -> put(k, v.toString())
        }
      }
    }
}
