package io.github.dl4p1n.waypoint.data.sync

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Synced rows the phone keeps out of its database (sync/schema.json's android_private): the PC's bank profiles. Each
 * row is kept by "table/uid" with its columns, minus id. Nothing here is ever logged.
 */
interface PrivateRows {
  fun read(): Map<String, Map<String, Any?>>

  /** Writes each row given, or takes it away when it's null. */
  fun write(changes: Map<String, Map<String, Any?>?>)
}

/**
 * [PrivateRows] in sync_private.xml, which backup_rules.xml and data_extraction_rules.xml leave out of Android's
 * backups, as calendar links are. A restored phone starts without them, and its next sync after pairing again brings
 * them back. [changes] moves on after every write, so the pages that read them can read them again.
 */
class PrivateSyncRows(private val prefs: SharedPreferences) : PrivateRows {
  private val changed = MutableStateFlow(0)

  val changes: StateFlow<Int> get() = changed

  override fun read(): Map<String, Map<String, Any?>> =
    prefs.all.mapNotNull { (key, value) -> (value as? String)?.let { text -> runCatching { key to decode(text) }.getOrNull() } }.toMap()

  /** One row's columns, or null when there's none. */
  fun row(table: String, uid: String): Map<String, Any?>? = prefs.getString("$table/$uid", null)?.let { runCatching { decode(it) }.getOrNull() }

  override fun write(changes: Map<String, Map<String, Any?>?>) {
    if (changes.isEmpty()) return
    val edit = prefs.edit()
    for ((key, row) in changes) if (row == null) edit.remove(key) else edit.putString(key, encode(row))
    edit.commit()
    changed.value += 1
  }

  companion object {
    const val FILE = "sync_private"

    fun open(context: Context) = PrivateSyncRows(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    fun encode(row: Map<String, Any?>): String =
      JsonObject(
        row.mapValues { (_, v) ->
          when (v) {
            null -> JsonNull
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
          }
        }
      ).toString()

    fun decode(text: String): Map<String, Any?> =
      Json.parseToJsonElement(text).jsonObject.mapValues { (_, v) ->
        val p = v as? JsonPrimitive
        when {
          p == null || p is JsonNull -> null
          p.isString -> p.content
          else -> p.longOrNull ?: p.booleanOrNull?.let { if (it) 1L else 0L } ?: p.doubleOrNull
        }
      }
  }
}

/** Rows in memory, for tests. */
class MemoryPrivateRows : PrivateRows {
  val rows = LinkedHashMap<String, Map<String, Any?>>()

  override fun read(): Map<String, Map<String, Any?>> = LinkedHashMap(rows)

  override fun write(changes: Map<String, Map<String, Any?>?>) {
    for ((key, row) in changes) if (row == null) rows.remove(key) else rows[key] = row
  }
}

/**
 * The phone's database as sync sees it, with the rows schema.json lists in android_private kept in [rows] instead of
 * the table: reads find them there, and writes go there, so the codec and the merge treat them like any other row
 * while their values never touch the database. Their stamps stay in sync_rows and sync_fields as usual.
 *
 * Writes wait until [commit], which the caller runs once the database's transaction has committed, so a merge that
 * rolls back leaves them as they were too. A record whose row isn't there (a phone restored from a backup, which leaves
 * them out) reads as unknown, so the next sync writes it again.
 */
class PrivatePhoneDb(private val inner: PhoneDb, schema: SyncSchema, private val rows: PrivateRows) : PhoneDb {
  private val privateUids: Map<String, List<String>> =
    schema.tables.filter { it.android != null && it.androidPrivate.isNotEmpty() }.associate { it.android!! to it.androidPrivate.sorted() }
  private val saved: Map<String, Map<String, Any?>> by lazy { rows.read() }
  private var pending = LinkedHashMap<String, Map<String, Any?>?>()

  override fun select(table: String, where: Map<String, Any?>): List<Map<String, Any?>> {
    val private = privateUids[table] ?: return inner.select(table, where)
    val fromDb = if (privateUid(table, where) != null) emptyList() else inner.select(table, where).filter { it["uid"] !in private }
    val kept = private.mapNotNull { uid -> current(table, uid)?.let { row -> mapOf<String, Any?>("id" to idOf(table, uid)) + row + ("uid" to uid) } }
    return fromDb + kept.filter { row -> where.all { (c, v) -> plain(row[c]) == plain(v) } }
  }

  override fun insert(table: String, values: Map<String, Any?>): Long {
    val uid = privateUid(table, mapOf("uid" to values["uid"])) ?: return inner.insert(table, values)
    put(table, uid, values)
    return idOf(table, uid)
  }

  override fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>) {
    val uid = privateUid(table, where) ?: return inner.update(table, where, values)
    current(table, uid)?.let { put(table, uid, it + values) }
  }

  override fun delete(table: String, where: Map<String, Any?>) {
    val uid = privateUid(table, where) ?: return inner.delete(table, where)
    pending["$table/$uid"] = null
  }

  override fun replace(table: String, values: Map<String, Any?>) {
    val uid = privateUid(table, mapOf("uid" to values["uid"])) ?: return inner.replace(table, values)
    put(table, uid, values)
  }

  override fun columns(table: String): List<PhoneColumn> = inner.columns(table)

  override fun savepoint(block: () -> Unit) {
    val before = LinkedHashMap(pending)
    try {
      inner.savepoint(block)
    } catch (e: Throwable) {
      pending = before
      throw e
    }
  }

  /** Writes what changed to [rows]. Run once the database's own writes have committed. Returns the table/uid of each. */
  fun commit(): Set<String> {
    if (pending.isEmpty()) return emptySet()
    val changed = LinkedHashMap(pending)
    pending = LinkedHashMap()
    rows.write(changed)
    return changed.keys
  }

  /** The private row [where] names, by its uid or the id it reads with, or null when it names none. */
  private fun privateUid(table: String, where: Map<String, Any?>): String? {
    val private = privateUids[table] ?: return null
    (where["uid"] as? String)?.let { return it.takeIf { uid -> uid in private } }
    val id = plain(where["id"]) as? Long ?: return null
    return if (id < 0) private.getOrNull((-id - 1).toInt()) else null
  }

  /** A private row's id: below zero, so it's never a real row's, and one for each uid. */
  private fun idOf(table: String, uid: String): Long = -(privateUids.getValue(table).indexOf(uid) + 1L)

  private fun current(table: String, uid: String): Map<String, Any?>? {
    val key = "$table/$uid"
    return if (key in pending) pending[key] else saved[key]
  }

  private fun put(table: String, uid: String, values: Map<String, Any?>) {
    pending["$table/$uid"] = values.filterKeys { it != "id" && it != "uid" }.mapValues { plain(it.value) }
  }

  private fun plain(v: Any?): Any? =
    when (v) {
      is Int -> v.toLong()
      is Short -> v.toLong()
      is Boolean -> if (v) 1L else 0L
      is Float -> v.toDouble()
      else -> v
    }
}
