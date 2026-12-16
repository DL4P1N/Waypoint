package io.github.dl4p1n.waypoint.data.sync

import androidx.test.platform.app.InstrumentationRegistry
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.sync.engine.SyncTriggers
import io.github.dl4p1n.waypoint.sync.engine.exec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Shared pieces for the sync tests on the device: the schema, the vectors, and a database with sync on. */
object SyncRoomTesting {
  val schema: SyncSchema by lazy { loadSyncSchema(InstrumentationRegistry.getInstrumentation().targetContext) }

  /** A vector file from sync/vectors, packed into the test APK's assets. */
  fun vectors(path: String): JsonObject =
    Json.parseToJsonElement(InstrumentationRegistry.getInstrumentation().context.assets.open(path).bufferedReader().use { it.readText() }).jsonObject

  fun mergeFiles(): List<String> = InstrumentationRegistry.getInstrumentation().context.assets.list("merge").orEmpty().sorted().map { "merge/$it" }

  fun memory(): WaypointDatabase = WaypointDatabase.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)

  /** Turns sync on as pairing would, with the clock at [wall] and the change log's triggers. */
  fun turnOn(db: WaypointDatabase, device8: String, wall: Long, counter: Int = 0, triggers: Boolean = true) {
    db.openHelper.writableDatabase.withSyncSql { sql ->
      sql.exec("INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, ?, ?, ?, 0, 0, 'QEFCQ0RFRkdISUpLTE1OTw')", device8, wall, counter)
      if (triggers) SyncTriggers.install(sql, schema)
    }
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
        "$name:${g.stamp}/${g.base}/${JsonObject(want.keys.associateWith { g.value[it] ?: JsonNull }).toSortedMap()}"
      }
    return "${actual.table}/${actual.uid} born=${actual.born} gone=null $groups"
  }

  fun plain(r: SyncRecord): String =
    if (r.gone != null) "${r.table}/${r.uid} born=${r.born} gone=${r.gone}"
    else "${r.table}/${r.uid} born=${r.born} gone=null " + r.groups.keys.sorted().joinToString(" ") { "$it:${r.groups.getValue(it).stamp}/${r.groups.getValue(it).base}/${r.groups.getValue(it).value.toSortedMap()}" }

  fun text(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  fun list(o: JsonObject, key: String): List<JsonObject> = (o[key] as? JsonArray).orEmpty().map { it.jsonObject }
}
