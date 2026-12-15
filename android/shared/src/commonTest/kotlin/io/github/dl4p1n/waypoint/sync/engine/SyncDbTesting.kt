package io.github.dl4p1n.waypoint.sync.engine

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The shared database with sync in it, opened as the iPhone opens it (SQLite bundled with the app): on the JVM
 * (jvmTest) and the iPhone simulator. The Android host tests can't open Room, so there these tests do nothing; the
 * app's instrumented tests run the same checks on Android's own SQLite.
 */
object SyncDbTesting {
  /** Runs [block] on a fresh in-memory database, or does nothing where none can be opened. */
  fun withDatabase(block: suspend (WaypointDatabase) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db) }
    } finally {
      db.close()
    }
  }

  /** Runs [block] in one write transaction. */
  suspend fun <T> WaypointDatabase.write(block: suspend (SyncSql) -> T): T = useWriterConnection { it.immediateTransaction { block(PooledSql(this)) } }

  /** The first column of the first row, as text. */
  suspend fun WaypointDatabase.one(query: String, vararg args: Any?): String? = write { it.text(query, *args) }

  suspend fun WaypointDatabase.exec(statement: String, vararg args: Any?) = write { it.exec(statement, *args) }

  /** Turns sync on as pairing would, with the clock at [wall] and the change log's triggers. */
  suspend fun turnOn(db: WaypointDatabase, device8: String, wall: Long, counter: Int = 0, triggers: Boolean = true) =
    db.write { sql ->
      sql.exec("INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, ?, 0, 0, 'QEFCQ0RFRkdISUpLTE1OTw')", device8, wall, counter)
      if (triggers) SyncTriggers.install(sql, VectorSchema.schema)
    }

  /**
   * A record compared the way the merge vectors mean it: only the groups the expected record lists, and in each
   * group the fields it lists. A field the phone leaves out (one the PC never had, still empty) counts as null.
   */
  fun projected(actual: SyncRecord, expected: SyncRecord): String {
    if (expected.gone != null || actual.gone != null) return "${actual.table}/${actual.uid} born=${actual.born} gone=${actual.gone}"
    val groups =
      expected.groups.keys.sorted().joinToString(" ") { name ->
        val g = actual.groups[name] ?: return@joinToString "$name:missing"
        val want = expected.groups.getValue(name).value
        "$name:${g.stamp}/${g.base}/${sortedText(want.keys.associateWith { g.value[it] ?: JsonNull })}"
      }
    return "${actual.table}/${actual.uid} born=${actual.born} gone=null $groups"
  }

  fun plain(r: SyncRecord): String =
    if (r.gone != null) "${r.table}/${r.uid} born=${r.born} gone=${r.gone}"
    else "${r.table}/${r.uid} born=${r.born} gone=null " + r.groups.keys.sorted().joinToString(" ") { "$it:${r.groups.getValue(it).stamp}/${r.groups.getValue(it).base}/${sortedText(r.groups.getValue(it).value)}" }

  fun text(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  fun list(o: JsonObject, key: String): List<JsonObject> = (o[key] as? JsonArray).orEmpty().map { it.jsonObject }
}
