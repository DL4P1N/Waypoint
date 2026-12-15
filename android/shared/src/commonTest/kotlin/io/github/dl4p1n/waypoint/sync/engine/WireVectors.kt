package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.WireError
import io.github.dl4p1n.waypoint.sync.SyncVectorCase
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The wire vectors, on the phone's side: values, and rows to records and back (PhoneCodec). */
object WireVectors {
  val zone: TimeZone = TimeZone.of("America/Chicago")

  /** The phone's stamp device in every wire case. */
  const val PHONE = "77d0e1aa"

  /** A phone column holding a local id, and the table it points into, for comparing rows through uids. */
  val REFERENCES: Map<String, Map<String, String>> =
    mapOf(
      "items" to mapOf("parent_item_id" to "items", "filter_id" to "todo_filters"),
      "reminders" to mapOf("item_id" to "items"),
      "item_history" to mapOf("item_id" to "items", "undoes_id" to "item_history"),
      "list_entries" to mapOf("list_id" to "lists"),
      "activation_sessions" to mapOf("item_id" to "items", "step_id" to "items"),
      "note_folders" to mapOf("parent_id" to "note_folders"),
      "notes" to mapOf("folder_id" to "note_folders"),
      "reminder_answers" to mapOf("item_id" to "items"),
      "dose_taken" to mapOf("item_id" to "items"),
      "waiting_on" to mapOf("item_id" to "items"),
      "feedback" to mapOf("item_id" to "items"),
    )

  /** Embedded child tables, whose rows the codec makes afresh with their own uid, so uid and changed_at aren't compared. */
  private val CHILDREN = setOf("reminders", "waiting_on")

  fun run(case: SyncVectorCase) = runBlocking { if (case.file.endsWith("values.json")) values(case) else records(case) }

  private fun values(case: SyncVectorCase) {
    val j = case.json
    val type = j.getValue("type").jsonPrimitive.content
    val wire = j.getValue("wire")
    when {
      j["error"]?.jsonPrimitive?.booleanOrNull == true -> assertFailsWith<WireError>(case.toString()) { WireValues.toDb(type, wire) }
      type == "history_reminders" -> {
        val android = j["android"]
        assertEquals((android as? JsonPrimitive)?.takeIf { it.isString }?.content, WireValues.historyRemindersToDb(wire), case.toString())
        assertEquals(j["android_reads"] ?: wire, WireValues.historyRemindersToWire((android as? JsonPrimitive)?.takeIf { it.isString }?.content), case.toString())
      }
      "android_note" in j -> {
        val local = j.getValue("android_note").jsonPrimitive.content
        assertEquals(local, WireValues.instantToLocal(wire.jsonPrimitive.content, zone), case.toString())
        assertEquals(wire.jsonPrimitive.content, WireValues.localToInstant(local, zone), case.toString())
      }
      else -> {
        val db = value(j.getValue("db"))
        assertEquals(db, MemoryPhoneDb.plain(WireValues.toDb(type, wire)), case.toString())
        assertEquals(wire, WireValues.toWire(type, db), case.toString())
      }
    }
  }

  private suspend fun records(case: SyncVectorCase) {
    val android = case.json["android"] as? JsonObject ?: return // A case about the PC alone.
    val records = case.json.getValue("records").jsonArray.map { SyncJson.record(it.jsonObject) }
    val direction = android.getValue("direction").jsonPrimitive.content
    if (direction != "from_record") toRecord(case, android, records)
    if (direction != "to_record") fromRecord(case, android, records)
  }

  /** What the phone keeps apart from its database (schema.json's android_private), keyed table/uid. */
  private fun privateRows(rows: JsonElement?): MemoryPrivateRows =
    MemoryPrivateRows().also { kept -> (rows as? JsonObject).orEmpty().forEach { (key, row) -> kept.rows[key] = row.jsonObject.mapValues { value(it.value) } } }

  private suspend fun toRecord(case: SyncVectorCase, android: JsonObject, expected: List<SyncRecord>) {
    val memory = MemoryPhoneDb()
    val db = PrivatePhoneDb(memory, VectorSchema.schema, privateRows(android["private"]))
    load(memory, android.getValue("rows").jsonObject)
    for ((key, s) in (android["sync"] as? JsonObject).orEmpty()) {
      val (table, uid) = key.split('/', limit = 2)
      val o = s.jsonObject
      db.replace("sync_rows", mapOf("table_name" to table, "uid" to uid, "born" to o.text("born"), "hlc" to o.text("born"), "gone" to o.text("gone"), "seq" to 0L, "via" to null))
      for ((grp, f) in o.getValue("fields").jsonObject) {
        val held = f.jsonObject["held"]?.let { Json.encodeToString(JsonElement.serializer(), it) }
        db.replace("sync_fields", mapOf("table_name" to table, "uid" to uid, "grp" to grp, "stamp" to f.jsonObject.text("stamp"), "base" to f.jsonObject.text("base"), "held" to held))
      }
    }
    for (h in (android["held"] as? JsonArray).orEmpty()) {
      val r = SyncJson.record(h.jsonObject)
      db.replace("sync_held", mapOf("table_name" to r.table, "uid" to r.uid, "record" to SyncJson.text(r), "waiting_for" to null))
    }
    val (known, _) = PhoneCodec(VectorSchema.schema, zone, db, PHONE).readAll()
    assertEquals(show(expected), show(known.values.map { it.record }), "$case: to_record")
  }

  private suspend fun fromRecord(case: SyncVectorCase, android: JsonObject, records: List<SyncRecord>) {
    val db = MemoryPhoneDb()
    (android["before"] as? JsonObject)?.let { load(db, it) }
    val kept = privateRows(android["private_before"])
    val privateDb = PrivatePhoneDb(db, VectorSchema.schema, kept)
    val codec = PhoneCodec(VectorSchema.schema, zone, privateDb, PHONE)
    val merger = SyncMerger(VectorSchema.schema, SyncApp.PHONE) { null }
    val byKey = records.associateBy { "${it.table}/${it.uid}" }
    val ordered = records.sortedBy { VectorSchema.schema.order(it.table) }
    repeat(2) { for (r in ordered) codec.write(r, 1, null, r.gone == null && merger.shows(r) { byKey[it] }) }
    privateDb.commit()
    if ("private" in android) {
      val want = sortedText((android["private"] as JsonObject).mapValues { (_, row) -> sortedText(row.jsonObject.mapValues { value(it.value) }) })
      assertEquals(want, sortedText(kept.rows.mapValues { sortedText(it.value) }), "$case: from_record private")
    }
    val rows = android.getValue("rows").jsonObject
    for ((table, expected) in rows) {
      val want = normalize(table, expected.jsonArray.map { row -> row.jsonObject.mapValues { value(it.value) } }, expectedIds(rows))
      val got = normalize(table, db.rows(table), actualIds(db))
      assertEquals(want, got, "$case: from_record rows of $table")
    }
    val heldKeys = db.rows("sync_held").map { "${it["table_name"]}/${it["uid"]}" }.toSet()
    val sync = LinkedHashMap<String, String>()
    for (row in db.rows("sync_rows")) {
      val key = "${row["table_name"]}/${row["uid"]}"
      if (key in heldKeys) continue
      val fields = db.rows("sync_fields").filter { it["table_name"] == row["table_name"] && it["uid"] == row["uid"] }.sortedBy { it["grp"] as String }
      sync[key] = "born=${row["born"]} gone=${row["gone"]} " + fields.joinToString(" ") { "${it["grp"]}:${it["stamp"]}/${it["base"]}/${it["held"]?.let { h -> Json.parseToJsonElement(h as String) }}" }
    }
    val want = LinkedHashMap<String, String>()
    for ((key, s) in (android["sync"] as? JsonObject).orEmpty()) {
      val o = s.jsonObject
      val fields = o.getValue("fields").jsonObject.entries.sortedBy { it.key }
      want[key] = "born=${o.text("born")} gone=${o.text("gone")} " + fields.joinToString(" ") { (grp, f) -> "$grp:${f.jsonObject.text("stamp")}/${f.jsonObject.text("base")}/${f.jsonObject["held"]}" }
    }
    assertEquals(sortedText(want), sortedText(sync), "$case: from_record sync")
    val wantHeld = (android["held"] as? JsonArray).orEmpty().map { SyncJson.record(it.jsonObject) }
    assertEquals(show(wantHeld), show(db.rows("sync_held").map { SyncJson.parse(it["record"] as String) }), "$case: from_record held")
  }

  private fun load(db: MemoryPhoneDb, rows: JsonObject) {
    for ((table, list) in rows) for (row in list.jsonArray) db.insertNow(table, row.jsonObject.mapValues { value(it.value) })
  }

  private fun expectedIds(rows: JsonObject): Map<String, Map<Long, String>> =
    rows.mapValues { (_, list) -> list.jsonArray.associate { r -> (value(r.jsonObject.getValue("id")) as Long) to r.jsonObject.text("uid")!! } }

  private fun actualIds(db: MemoryPhoneDb): Map<String, Map<Long, String>> =
    REFERENCES.values.flatMap { it.values }.toSet().associateWith { t -> db.rows(t).associate { (it["id"] as Long) to (it["uid"] as String) } }

  /** Rows as a set, ids dropped and references read through the uid they point to. */
  private fun normalize(table: String, rows: List<Map<String, Any?>>, ids: Map<String, Map<Long, String>>): List<String> {
    val refs = REFERENCES[table].orEmpty()
    return rows
      .filterNot { table == "reminders" && it["came_back"] == 1L }
      .map { row ->
        sortedText(
          row
            .filterKeys { it != "id" && !(table in CHILDREN && (it == "uid" || it == "changed_at")) }
            .mapValues { (c, v) -> refs[c]?.let { t -> (v as Long?)?.let { id -> ids[t]?.get(id) ?: "missing $t $id" } } ?: v }
        )
      }
      .sorted()
  }

  private fun show(records: List<SyncRecord>): String = records.map(::normal).sorted().joinToString("\n")

  private fun normal(r: SyncRecord): String =
    r.table + "/" + r.uid + " born=" + r.born + " gone=" + r.gone + " " + r.groups.entries.sortedBy { it.key }.map { (k, g) -> "$k:${g.stamp}/${g.base}/${sortedText(g.value)}" }

  fun value(e: JsonElement): Any? =
    when {
      e is JsonNull -> null
      e is JsonPrimitive && e.isString -> e.content
      e is JsonPrimitive -> e.longOrNull ?: e.booleanOrNull?.let { if (it) 1L else 0L } ?: e.content.toDouble()
      else -> e.toString()
    }

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
