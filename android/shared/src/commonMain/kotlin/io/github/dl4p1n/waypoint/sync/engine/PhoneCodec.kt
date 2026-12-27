package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.KnownRecord
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncField
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.data.sync.SyncTable
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A column of one of the phone's tables. [type] is SQLite's (TEXT, INTEGER, REAL). */
data class PhoneColumn(val name: String, val type: String, val notNull: Boolean, val default: String?)

/**
 * The phone's database as the sync codec sees it: plain rows of plain values (Long, String, Double or null), found
 * and changed by column equality. SQLite stands behind it on the phone ([SqlitePhoneDb]), and a map in the tests, so
 * both run the same codec. Every call is suspending, since Room hands out its connection only that way.
 */
interface PhoneDb {
  suspend fun select(table: String, where: Map<String, Any?>): List<Map<String, Any?>>

  suspend fun insert(table: String, values: Map<String, Any?>): Long

  suspend fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>)

  suspend fun delete(table: String, where: Map<String, Any?>)

  /** Inserts, or replaces the row with the same primary key. */
  suspend fun replace(table: String, values: Map<String, Any?>)

  suspend fun columns(table: String): List<PhoneColumn>

  /**
   * The rows a read-only SQL statement gives, or null where there is no SQL behind this (the tests' map), so the
   * caller reads the long way round. Only for finding which records to read: values still go through [select].
   */
  suspend fun query(sql: String, vararg args: Any?): List<Map<String, Any?>>? = null

  /** Runs [block] so that, if it throws, nothing it changed stays. */
  suspend fun savepoint(block: suspend () -> Unit)
}

/**
 * Turns the phone's rows and sync state into records and back (docs/design/sync-design.md 1.2 to 1.5, sync/schema.json):
 * columns the phone has go in its tables, everything else in sync_fields.held, records it can't show whole in
 * sync_held. Ids become uids on the way out and back again on the way in. [zone] is the phone's own, for
 * notes.created_at. [device] is this phone's 8 hex stamp device: a field only the phone has (pc: null) is sent while it
 * holds a value or when this phone made the group's latest change, so a PC that never had it isn't sent a null it
 * didn't ask for. One the PC sent back empty is marked in held, so it reads back as it came.
 */
class PhoneCodec(private val schema: SyncSchema, private val zone: TimeZone, private val db: PhoneDb, private val device: String?) {

  /** Every record the phone knows, with the peer each came from, and what sync_held keeps waiting. */
  suspend fun readAll(): Pair<Map<String, KnownRecord>, Map<String, HeldRecord>> {
    val known = LinkedHashMap<String, KnownRecord>()
    for (row in db.select("sync_rows", emptyMap())) {
      val table = row["table_name"] as String
      val uid = row["uid"] as String
      read(table, uid)?.let { known["$table/$uid"] = KnownRecord(it, row["via"] as String?) }
    }
    val held = LinkedHashMap<String, HeldRecord>()
    for (row in db.select("sync_held", emptyMap())) {
      val record = SyncJson.parse(row["record"] as String)
      val k = "${record.table}/${record.uid}"
      val waitingFor = row["waiting_for"] as String?
      if (waitingFor == null) {
        if (k !in known) known[k] = KnownRecord(record, null)
        held[k] = HeldRecord(record, null)
      } else held[k] = HeldRecord(record, waitingFor)
    }
    return known to held
  }

  /** One record as the phone keeps it, or null when the phone doesn't know it. */
  suspend fun read(table: String, uid: String): SyncRecord? {
    val spec = schema.table(table) ?: return null
    val key = mapOf("table_name" to table, "uid" to uid)
    val sr = db.select("sync_rows", key).firstOrNull()
    val heldWhole = db.select("sync_held", key).firstOrNull()?.takeIf { it["waiting_for"] == null }
    if (sr?.get("gone") != null) return SyncRecord(table, uid, sr["born"] as String, sr["gone"] as String, emptyMap())
    if (heldWhole != null) return SyncJson.parse(heldWhole["record"] as String)
    if (sr == null) return null
    val born = sr["born"] as String
    val (phoneTable, route) = locate(spec, uid) ?: return null
    val row = db.select(phoneTable, mapOf("uid" to uid)).first()
    val columns = db.columns(phoneTable).map { it.name }.toSet()
    val fields = db.select("sync_fields", key).associateBy { it["grp"] as String }
    val heldAll = fields.values.mapNotNull { heldOf(it) }.fold(emptyMap<String, JsonElement>()) { acc, h -> acc + h }
    val groups = LinkedHashMap<String, SyncGroup>()
    for (g in spec.groups) {
      val f = fields[g.name]
      val held = heldOf(f).orEmpty()
      val values = LinkedHashMap<String, JsonElement>()
      var fromRow = false
      for (field in g.fields) {
        if (route != null && g.name == "kind") {
          values[field.name] = JsonPrimitive(route.kinds.first())
          fromRow = true
          continue
        }
        val column = columnFor(spec, route, field, columns)
        val embedded = if (route == null) embeddedOnPhone(spec, field) else null
        when {
          column != null -> {
            val stamp = f?.get("stamp") as String? ?: born
            if (field.pcHasNone && row[column] == null && stamp.substringAfterLast('-') != device && field.name !in held) continue
            val wire = toWire(spec, route, field, row[column], heldAll)
            values[field.name] = if (field.isReference && wire is JsonNull && field.name in held) held.getValue(field.name) else wire
            fromRow = true
          }
          embedded != null -> {
            values[field.name] = readEmbedded(embedded, row["id"] as Long)
            fromRow = true
          }
          field.name in held -> values[field.name] = held.getValue(field.name)
        }
      }
      if (!fromRow && held.isEmpty()) continue
      groups[g.name] = SyncGroup(f?.get("stamp") as String? ?: born, f?.get("base") as String?, JsonObject(values))
    }
    return SyncRecord(table, uid, born, null, groups)
  }

  /**
   * Writes a record as the phone keeps it: its row (or none, once deleted or when it's held whole), its sync_rows
   * entry with [seq] and [via], and sync_fields for each group changed since birth or with held values. A row's
   * changed_at is set from the record's newest stamp, so it reads the same on every device.
   */
  /** How many rows [write] took out of a phone table (a record deleted, hidden, or moved to another table). */
  var removed = 0
    private set

  /**
   * Writes one record. True when a reference in it names a row that isn't here (yet), so writing it again once the
   * rest of the set is in may find it.
   */
  suspend fun write(record: SyncRecord, seq: Long, via: String?, shown: Boolean): Boolean {
    var unresolved = false
    val spec = schema.table(record.table) ?: error("${record.table} isn't in sync/schema.json")
    val key = mapOf("table_name" to record.table, "uid" to record.uid)
    db.delete("sync_held", key)
    db.delete("sync_fields", key)
    val newest = SyncJson.newest(record)
    db.replace("sync_rows", key + mapOf("born" to record.born, "hlc" to newest, "gone" to record.gone, "seq" to seq, "via" to via))
    if (record.gone != null || !shown) {
      removeRows(spec, record.uid, keep = null)
      if (record.gone == null) db.replace("sync_held", key + mapOf("record" to SyncJson.text(record), "waiting_for" to null))
      return false
    }
    val kind = SyncMerger.text(record.groups["kind"]?.value?.get("kind"))
    val route = spec.androidRoutes.firstOrNull { kind in it.kinds }
    val phoneTable = route?.table ?: spec.android ?: error("${record.table} has no phone table")
    removeRows(spec, record.uid, keep = phoneTable)
    val columns = db.columns(phoneTable).associateBy { it.name }
    val existing = db.select(phoneTable, mapOf("uid" to record.uid)).firstOrNull()
    val flat = SyncMerger.flat(record)
    val values = LinkedHashMap<String, Any?>()
    val heldByGroup = LinkedHashMap<String, LinkedHashMap<String, JsonElement>>()
    val embeddedLists = ArrayList<Pair<SyncTable.Embedded, JsonArray>>()
    for (g in spec.groups) {
      val group = record.groups[g.name]
      for (field in g.fields) {
        if (route != null && g.name == "kind") continue
        val present = group != null && field.name in group.value
        val wire = group?.value?.get(field.name)
        val column = columnFor(spec, route, field, columns.keys)
        val embedded = if (route == null) embeddedOnPhone(spec, field) else null
        when {
          embedded != null -> if (present) embeddedLists += embedded to (wire as? JsonArray ?: JsonArray(listOfNotNull(wire as? JsonObject)))
          column == null -> if (present) heldByGroup.getOrPut(g.name) { LinkedHashMap() }[field.name] = wire!!
          !present -> if (existing == null) defaultFor(field, columns.getValue(column))?.let { values[column] = it.value }
          field.pcHasNone && wire is JsonNull && group.stamp.substringAfterLast('-') != device -> {
            // The PC sent the phone's own field back empty: say so, so it reads back as sent.
            heldByGroup.getOrPut(g.name) { LinkedHashMap() }[field.name] = JsonNull
            values[column] = null
          }
          // A TEXT reference column keeps the uid itself (import_matches.item_uid: a purchase lives in expenses, not items).
          field.isReference && columns.getValue(column).type.equals("TEXT", true) -> values[column] = SyncMerger.text(wire)
          field.isReference -> {
            val id = resolve(field, wire, flat)
            if (id == null && wire !is JsonNull) {
              heldByGroup.getOrPut(g.name) { LinkedHashMap() }[field.name] = wire!!
              unresolved = true
            }
            values[column] = id
          }
          else -> values[column] = toDb(route, field, wire)
        }
      }
    }
    values["uid"] = record.uid
    if ("changed_at" in columns) values["changed_at"] = WireValues.instantOf(Stamp.wallOf(newest))
    val rowId: Long
    if (existing == null) {
      for (c in columns.values) if (c.notNull && c.name !in values && c.name != "id" && c.default == null) values[c.name] = blank(c)
      rowId = db.insert(phoneTable, values)
    } else {
      // An update that changes nothing is left out, so the row's own stamp trigger doesn't take it for a new change.
      if (values.any { (k, v) -> existing[k] != v }) db.update(phoneTable, mapOf("uid" to record.uid), values)
      rowId = existing["id"] as Long
    }
    for ((child, list) in embeddedLists) writeEmbedded(child, rowId, list, values["changed_at"])
    for (g in spec.groups) {
      val group = record.groups[g.name] ?: continue
      val held = heldByGroup[g.name]
      if (group.stamp == record.born && group.base == null && held.isNullOrEmpty()) continue
      db.replace("sync_fields", key + mapOf("grp" to g.name, "stamp" to group.stamp, "base" to group.base, "held" to held?.takeIf { it.isNotEmpty() }?.let { text(JsonObject(it)) }))
    }
    return unresolved
  }

  /**
   * Takes in values this phone held from before it had a place for them (docs/design/sync-design.md 1.2): a group's held
   * value for a field that now has a column or a child table here moves into it, keeping its stamps. Run with
   * applying = 1, so it isn't logged as a change. Returns the table/uid of each record it changed.
   */
  suspend fun adoptHeldFields(): List<String> {
    val adopted = ArrayList<String>()
    val byRecord = (heldWithAPlace() ?: db.select("sync_fields", emptyMap()).filter { it["held"] != null }).groupBy { (it["table_name"] as String) to (it["uid"] as String) }
    for ((key, rows) in byRecord) {
      val (table, uid) = key
      val spec = schema.table(table) ?: continue
      val (phoneTable, route) = locate(spec, uid) ?: continue
      val columns = db.columns(phoneTable).map { it.name }.toSet()
      // Each group's held values for fields that now have a place here.
      val taken = LinkedHashMap<String, Map<String, JsonElement>>()
      for (f in rows) {
        val held = heldOf(f) ?: continue
        val group = spec.group(f["grp"] as String) ?: continue
        val takes = group.fields.filter { it.name in held && !isEmptyMark(it, held) && (columnFor(spec, route, it, columns) != null || (route == null && embeddedOnPhone(spec, it) != null)) }
        if (takes.isNotEmpty()) taken[group.name] = takes.associate { it.name to held.getValue(it.name) }
      }
      if (taken.isEmpty()) continue
      val record = read(table, uid) ?: continue
      val groups = LinkedHashMap(record.groups)
      for ((name, values) in taken) groups[name]?.let { g -> groups[name] = g.copy(value = JsonObject(g.value + values)) }
      val row = db.select("sync_rows", mapOf("table_name" to table, "uid" to uid)).first()
      write(record.copy(groups = groups), row["seq"] as Long, row["via"] as String?, shown = true)
      adopted += "$table/$uid"
    }
    return adopted
  }

  /**
   * The mark [write] leaves for a field only the phone has that came back empty from another device: null in held,
   * beside the empty column. There's nothing in it to take in, and it has to stay for the record to read as it came.
   */
  private fun isEmptyMark(field: SyncField, held: Map<String, JsonElement>): Boolean = field.pcHasNone && held[field.name] is JsonNull

  /**
   * The sync_fields rows whose held values may have a place on this phone now, found by SQL so a phone with ten
   * thousand rows doesn't read every one to learn there are none: the row is in a table with a column (or child table)
   * for a field its held text names. It may give a row too many, never one too few. Null where there's no SQL.
   */
  private suspend fun heldWithAPlace(): List<Map<String, Any?>>? {
    val found = ArrayList<Map<String, Any?>>()
    for (spec in schema.tables) {
      val places = listOfNotNull(spec.android?.let { it to null as SyncTable.Route? }) + spec.androidRoutes.map { it.table to it }
      for ((phoneTable, route) in places) {
        val columns = db.columns(phoneTable).map { it.name }.toSet()
        val fields = spec.fields.map { it.second }.filter { columnFor(spec, route, it, columns) != null || (route == null && embeddedOnPhone(spec, it) != null) }
        if (fields.isEmpty()) continue
        // A field only the phone has that holds null is the empty mark, not a value.
        val named = fields.joinToString(" OR ") { if (it.pcHasNone) "(instr(f.held, ?) > 0 AND instr(f.held, ?) = 0)" else "instr(f.held, ?) > 0" }
        val args = fields.flatMap { f -> if (f.pcHasNone) listOf("\"${f.name}\":", "\"${f.name}\":null") else listOf("\"${f.name}\":") }
        val rows =
          db.query("SELECT f.* FROM sync_fields f WHERE f.table_name = ? AND f.held IS NOT NULL AND ($named) AND EXISTS (SELECT 1 FROM `$phoneTable` t WHERE t.uid = f.uid)", spec.name, *args.toTypedArray())
            ?: return null
        found += rows
      }
    }
    return found
  }

  /** Whether a row that stays gets another of what a same-name join goes by, such as a list's name. */
  fun keyChanged(before: SyncRecord?, after: SyncRecord): Boolean {
    if (before == null || before.gone != null || after.gone != null) return false
    val key = schema.table(after.table)?.joins?.firstOrNull()?.key ?: return false
    val was = SyncMerger.flat(before)
    val now = SyncMerger.flat(after)
    return key.any { was[it] != now[it] }
  }

  /** The row gives up that key until it's written, so another can take it, as the PC's ParkKey does. */
  suspend fun freeKey(record: SyncRecord) {
    val spec = schema.table(record.table) ?: return
    val table = spec.android ?: return
    val columns = db.columns(table).filter { it.type.equals("TEXT", true) }.map { it.name }.toSet()
    val key = spec.joins.firstOrNull()?.key.orEmpty()
    val column = spec.fields.map { it.second }.filter { it.name in key && !it.isReference }.firstNotNullOfOrNull { columnFor(spec, null, it, columns) } ?: return
    val row = db.select(table, mapOf("uid" to record.uid)).firstOrNull() ?: return
    val value = row[column] ?: return
    db.update(table, mapOf("uid" to record.uid), mapOf(column to "$value\u0001${record.uid}"))
  }

  /** Keeps a record that waits for its parent [waitingFor] in sync_held, out of the phone's own tables. */
  suspend fun writeWaiting(record: SyncRecord, waitingFor: String) {
    db.replace("sync_held", mapOf("table_name" to record.table, "uid" to record.uid, "record" to SyncJson.text(record), "waiting_for" to waitingFor))
  }

  suspend fun dropHeld(table: String, uid: String) = db.delete("sync_held", mapOf("table_name" to table, "uid" to uid))

  /** The phone table a record's row is in, and the route that put it there. */
  suspend fun locate(spec: SyncTable, uid: String): Pair<String, SyncTable.Route?>? {
    spec.android?.let { if (db.select(it, mapOf("uid" to uid)).isNotEmpty()) return it to null }
    for (route in spec.androidRoutes) if (db.select(route.table, mapOf("uid" to uid)).isNotEmpty()) return route.table to route
    return null
  }

  private suspend fun removeRows(spec: SyncTable, uid: String, keep: String?) {
    for (table in listOfNotNull(spec.android) + spec.androidRoutes.map { it.table }) {
      if (table == keep) continue
      val row = db.select(table, mapOf("uid" to uid)).firstOrNull() ?: continue
      if (table == "note_folders") {
        db.update("notes", mapOf("folder_id" to row["id"]), mapOf("folder_id" to null))
        db.update("note_folders", mapOf("parent_id" to row["id"]), mapOf("parent_id" to null))
      }
      if (table == spec.android) for (e in spec.embedded) e.androidParentKey?.let { db.delete(e.name, mapOf(it to row["id"])) }
      db.delete(table, mapOf("id" to row["id"]))
      removed++
    }
  }

  private fun columnFor(spec: SyncTable, route: SyncTable.Route?, field: SyncField, columns: Set<String>): String? {
    val column = if (route != null) route.columns[field.name] else if (field.embedded != null) null else field.androidColumn
    return column?.takeIf { it in columns }
  }

  private fun embeddedOnPhone(spec: SyncTable, field: SyncField): SyncTable.Embedded? =
    field.embedded?.let { name -> spec.embedded.firstOrNull { it.name == name && it.androidParentKey != null } }

  /** A row's embedded children as the wire has them: a sorted list, or for a single child (a wait) its object or null. */
  private suspend fun readEmbedded(e: SyncTable.Embedded, parentId: Long): JsonElement {
    val rows = embeddedRows(e, parentId)
    return if (e.single) rows.firstOrNull() ?: JsonNull else WireValues.sortReminders(rows)
  }

  private suspend fun embeddedRows(e: SyncTable.Embedded, parentId: Long): List<JsonObject> =
    db.select(e.name, mapOf(e.androidParentKey!! to parentId))
      .filter { row -> e.androidLocalRows.none { (c, v) -> (row[c] as? Long) == v } }
      .map { row -> JsonObject(e.elements.associate { el -> el.name to WireValues.toWire(el.type, row[el.androidColumn ?: el.name]) }) }

  private suspend fun writeEmbedded(e: SyncTable.Embedded, parentId: Long, list: JsonArray, changedAt: Any?) {
    val parentKey = e.androidParentKey!!
    val wanted = list.map { it.jsonObject }.let { if (e.single) it.take(1) else it }
    // An update that changes nothing is left out, so the parent's group isn't taken for a new change.
    if (readEmbedded(e, parentId) == (if (e.single) wanted.firstOrNull() ?: JsonNull else WireValues.sortReminders(wanted))) return
    val ours = e.androidLocalRows.mapValues { 0L }
    db.delete(e.name, mapOf(parentKey to parentId) + ours)
    for (o in wanted) {
      val row = LinkedHashMap<String, Any?>()
      row[parentKey] = parentId
      for (el in e.elements) row[el.androidColumn ?: el.name] = WireValues.toDb(el.type, o[el.name] ?: el.default)
      row["uid"] = ""
      row["changed_at"] = changedAt
      db.insert(e.name, row + ours)
    }
  }

  private suspend fun toWire(spec: SyncTable, route: SyncTable.Route?, field: SyncField, db: Any?, heldAll: Map<String, JsonElement>): JsonElement =
    when {
      // A row that never had its made group (a record that came without it leaves the column empty) sends none.
      route != null && field.name == "created_at" && field.type == "instant" ->
        db?.toString()?.takeIf { it.isNotEmpty() }?.let { JsonPrimitive(WireValues.localToInstant(it, zone)) } ?: JsonNull
      field.type == "history_reminders" -> WireValues.historyRemindersToWire(db as String?)
      field.isReference && db is String -> JsonPrimitive(db)
      field.isReference -> {
        val id = db as? Long
        if (id == null) JsonNull else phoneTargets(field, heldAll).firstNotNullOfOrNull { t -> this.db.select(t, mapOf("id" to id)).firstOrNull()?.get("uid") as String? }?.let(::JsonPrimitive) ?: JsonNull
      }
      else -> WireValues.toWire(field.type, db)
    }

  private fun toDb(route: SyncTable.Route?, field: SyncField, wire: JsonElement?): Any? =
    when {
      route != null && field.name == "created_at" && field.type == "instant" -> SyncMerger.text(wire)?.let { WireValues.instantToLocal(it, zone) }
      route != null && field.name == "body" -> SyncMerger.text(wire) ?: ""
      field.type == "history_reminders" -> WireValues.historyRemindersToDb(wire)
      else -> WireValues.toDb(field.type, wire)
    }

  /** The phone tables a reference may point into, given the record's values (History's source picks items). */
  private fun phoneTargets(field: SyncField, values: Map<String, JsonElement>): List<String> =
    field.targets(values).mapNotNull { schema.table(it)?.android }

  private suspend fun resolve(field: SyncField, wire: JsonElement?, values: Map<String, JsonElement>): Long? {
    val uid = SyncMerger.text(wire) ?: return null
    return phoneTargets(field, values).firstNotNullOfOrNull { t -> db.select(t, mapOf("uid" to uid)).firstOrNull()?.get("id") as Long? }
  }

  private class Value(val value: Any?)

  private fun defaultFor(field: SyncField, column: PhoneColumn): Value? =
    when {
      field.default != null -> Value(WireValues.toDb(field.type, field.default))
      column.default != null -> null
      column.notNull -> Value(blank(column))
      else -> Value(null)
    }

  private fun blank(c: PhoneColumn): Any = if (c.type.equals("INTEGER", true)) 0L else if (c.type.equals("REAL", true)) 0.0 else ""

  private fun heldOf(row: Map<String, Any?>?): Map<String, JsonElement>? = (row?.get("held") as String?)?.let { Json.parseToJsonElement(it).jsonObject }

  private fun text(o: JsonObject): String = SyncJson.json.encodeToString(JsonElement.serializer(), o)

  companion object {
    /** A held value written for tests and logs, the way sync_fields keeps it. */
    fun heldJson(values: Map<String, JsonElement>): String = SyncJson.json.encodeToString(JsonElement.serializer(), buildJsonObject { values.forEach { (k, v) -> put(k, v) } })
  }
}
