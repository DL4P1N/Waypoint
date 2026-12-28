package io.github.dl4p1n.waypoint.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * sync/schema.json, the contract shared with the PC, read once: every synced table in merge order, its groups and
 * fields, references, embedded children, joins, and where the phone keeps each field. The app packs the very same
 * file as an asset (see build.gradle.kts), so the phone and the PC can't drift apart.
 */
class SyncSchema(json: JsonObject) {
  val version: Int = json.getValue("schema").jsonPrimitive.content.toInt()
  val tables: List<SyncTable> = json.getValue("tables").jsonArray.map { SyncTable(it.jsonObject) }
  private val byName = tables.associateBy { it.name }

  /** Changes whenever the file does, so a phone can tell it was last looked over by a version with other rules. */
  val fingerprint: String = json.toString().hashCode().toUInt().toString(16)

  fun table(name: String): SyncTable? = byName[name]

  /** The merge order: parents first, as listed. */
  fun order(table: String): Int = tables.indexOfFirst { it.name == table }.let { if (it < 0) Int.MAX_VALUE else it }

  /**
   * Whether the record [table]/[uid] is one that syncs, as far as its table's only_keys says: a preference syncs only
   * when its uid is pref:<key> for a listed key. Any other is one device's own, so it's never sent, and never taken from
   * the PC or a backup (docs/design/sync-design.md 1.8).
   */
  fun syncs(table: String, uid: String): Boolean = byName[table]?.onlyUids?.contains(uid) ?: true

  /** The settings and the tables this version syncs, kept with each peer's cursor (RoomSyncStore.cursorFor). */
  val takesIn: String = byName["preferences"]?.onlyUids.orEmpty().joinToString(",") { it.removePrefix("pref:") } + ";" + byName.keys.joinToString(",")

  companion object {
    fun parse(text: String): SyncSchema = SyncSchema(Json.parseToJsonElement(text).jsonObject)
  }
}

/** One synced table. [android] is the phone's table, or null when the phone keeps its records whole in sync_held. */
class SyncTable(json: JsonObject) {
  val name: String = json.text("name")!!
  val android: String? = json.text("android")

  /** The PC's table, or null when the PC has none yet and keeps these records whole in sync_held. */
  val pc: String? = json.text("pc")
  val groups: List<SyncField.Group> = json.getValue("groups").jsonArray.map { SyncField.Group(it.jsonObject) }
  val embedded: List<Embedded> = (json["embedded"] as? JsonArray).orEmpty().map { Embedded(it.jsonObject) }
  val joins: List<Join> = (json["join"] as? JsonArray).orEmpty().map { Join(it.jsonObject) }

  /** Rule 7's near join (join_near): see [NearJoin]. */
  val nearJoin: NearJoin? = (json["join_near"] as? JsonObject)?.let(::NearJoin)

  /** In a join, which group beats which whatever their stamps (join_keeps): see [JoinKeeps]. */
  val joinKeeps: JoinKeeps? = (json["join_keeps"] as? JsonObject)?.let(::JoinKeeps)

  /** Values a record must have for the phone to show it in [android]; null means every record. */
  val androidWhen: Map<String, Set<String>>? = (json["android_when"] as? JsonObject)?.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content }.toSet() }

  /**
   * Uids whose values the phone keeps out of its database, in app-private storage Android's backups leave out (the PC's
   * bank profiles). Only their stamps are in sync_rows and sync_fields. See [PrivatePhoneDb].
   */
  val androidPrivate: Set<String> = (json["android_private"] as? JsonObject)?.keys.orEmpty()

  /** The only uids that sync (only_keys, each as pref:<key>), or null when every record does. See [SyncSchema.syncs]. */
  val onlyUids: Set<String>? = (json["only_keys"] as? JsonArray)?.map { "pref:" + it.jsonPrimitive.content }?.toSet()

  /**
   * The settings a new pairing asks about (asked_keys, each as pref:<key>): the ones a person sets on either device.
   * See SettingsChoice.
   */
  val askedUids: Set<String> = (json["asked_keys"] as? JsonArray)?.map { "pref:" + it.jsonPrimitive.content }?.toSet().orEmpty()

  /** Records that land in another phone table, such as a Note in notes. */
  val androidRoutes: List<Route> = (json["android_routes"] as? JsonArray).orEmpty().map { Route(it.jsonObject) }

  fun group(name: String): SyncField.Group? = groups.firstOrNull { it.name == name }

  /** Every field, with the group it's in. */
  val fields: List<Pair<SyncField.Group, SyncField>> = groups.flatMap { g -> g.fields.map { g to it } }

  /** Every field that names another record by uid. */
  val references: List<SyncField> = fields.map { it.second }.filter { it.isReference }

  class Embedded(json: JsonObject) {
    val name: String = json.text("name")!!
    val field: String = json.text("field")!!
    val androidParentKey: String? = (json["parent_key"] as? JsonObject)?.text("android")
    val elements: List<SyncField> = json.getValue("element").jsonArray.map { SyncField(it.jsonObject) }

    /** One row at most, sent as an object or null (a wait), rather than a list. */
    val single: Boolean = json["single"]?.jsonPrimitive?.content == "true"

    /** A phone row with this column set to 1 is the phone's own and stays out of the list (a reminder that came back). */
    val androidLocalRows: Map<String, Long> =
      (json["android_local_rows"] as? JsonObject)?.filterValues { it is JsonPrimitive && !it.isString }?.mapValues { it.value.jsonPrimitive.content.toLong() }.orEmpty()
  }

  class Join(json: JsonObject) {
    /** The field values a record needs for this join: any one of the listed values for each field. */
    val whenValues: Map<String, Set<String>> = (json["when"] as? JsonObject)?.mapValues { (_, v) ->
      (v as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: setOf(v.jsonPrimitive.content)
    }.orEmpty()
    val key: List<String> = json.getValue("key").jsonArray.map { it.jsonPrimitive.content }
    val noCase: Boolean = json["nocase"]?.jsonPrimitive?.content == "true"
  }

  /**
   * Near enough, same thing (2026-12-13): two records one read sees a day or two apart from another, such as the same
   * bank row read from a checking file on one device and from bank sync on the other. Both records' [prefixField]
   * starts with [prefix], their [same] fields agree, their [day] dates are 1 to [days] days apart, and their [apartField]
   * starts with a different one of [apartKinds]. They join only when each is the other's only such record.
   */
  class NearJoin(json: JsonObject) {
    val prefixField: String = json.getValue("prefix").jsonObject.text("field")!!
    val prefix: String = json.getValue("prefix").jsonObject.text("value")!!
    val same: List<String> = json.getValue("same").jsonArray.map { it.jsonPrimitive.content }
    val day: String = json.text("day")!!
    val days: Int = json.getValue("days").jsonPrimitive.content.toInt()
    val apartField: String = json.getValue("apart").jsonObject.text("field")!!
    val apartKinds: List<String> = json.getValue("apart").jsonObject.getValue("kinds").jsonArray.map { it.jsonPrimitive.content }

    /**
     * The field, in [apartField]'s group, that keeps the other kind's key a record took (2026-12-13), or null. A join of
     * both kinds sets it; a record with one never joins by the only-candidate test, and one whose key is exactly one
     * other record's joins it.
     */
    val also: String? = json.text("also")
  }

  /** In a join, a [group] whose [field] isn't [over] beats one whose field is, and is stamped by the join so it stays. */
  class JoinKeeps(json: JsonObject) {
    val group: String = json.text("group")!!
    val field: String = json.text("field")!!
    val over: String = json.text("over")!!
  }

  class Route(json: JsonObject) {
    val kinds: Set<String> = json.getValue("when").jsonObject.getValue("kind").jsonArray.map { it.jsonPrimitive.content }.toSet()
    val table: String = json.text("table")!!

    /** Wire field to the phone column. */
    val columns: Map<String, String> = json.getValue("columns").jsonObject.mapValues { it.value.jsonPrimitive.content }
  }
}

/** One field of a group, or of an embedded child's element. */
class SyncField(json: JsonObject) {
  val name: String = json.text("name")!!
  val type: String = json.text("type")!!
  val required: Boolean = json["required"]?.jsonPrimitive?.content == "true"
  val default: JsonElement? = json["default"]

  /** The phone's column: the field's own name when left out, none when null. */
  val androidColumn: String? =
    when (val a = json["android"]) {
      null -> name
      is JsonNull -> null
      is JsonPrimitive -> a.content
      else -> null
    }

  /** True when the PC has no column for this field (it holds the value), so only the phone ever sets it. */
  val pcHasNone: Boolean = json["pc"] is JsonNull

  /** The embedded child table this field is kept in, if any. */
  val embedded: String? = json.text("embedded")

  /** The tables a uid can name. */
  val refTables: List<String> =
    when (val ref = json["ref"]) {
      is JsonPrimitive -> listOf(ref.content)
      is JsonArray -> ref.map { it.jsonPrimitive.content }
      else -> emptyList()
    }

  /** A uid whose table is picked by another field's value (History's item, by source). */
  val refBy: Pair<String, Map<String, String>>? =
    (json["ref_by"] as? JsonObject)?.let { it.text("field")!! to it.getValue("tables").jsonObject.mapValues { (_, v) -> v.jsonPrimitive.content } }

  val isReference: Boolean get() = type == "uid" && (refTables.isNotEmpty() || refBy != null)

  /** The tables this field's uid may name, given the record's other values. */
  fun targets(values: Map<String, JsonElement>): List<String> =
    refBy?.let { (field, tables) -> listOfNotNull(tables[(values[field] as? JsonPrimitive)?.content ?: "Capture"]) } ?: refTables

  class Group(json: JsonObject) {
    val name: String = json.text("name")!!
    val fields: List<SyncField> = json.getValue("fields").jsonArray.map { SyncField(it.jsonObject) }
  }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
