package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every column of every synced table on the phone is in sync/schema.json, in a group or as never sent, and every
 * column the schema names exists (docs/design/sync-design.md 1.6). It reads Room's exported schema for the current version,
 * so a column added to a synced table fails here until someone decides on purpose whether it syncs. The PC has the
 * same test against its own tables.
 */
class SyncSchemaTest {
  /** Room's exported schema for this version: table name to its columns. */
  private val room: Map<String, Set<String>> by lazy {
    SyncFiles.load("io.github.dl4p1n.waypoint.data.WaypointDatabase/${WaypointDatabase.VERSION}.json")
      .getValue("database").jsonObject.getValue("entities").jsonArray
      .associate { e -> e.jsonObject.string("tableName") to e.jsonObject.getValue("fields").jsonArray.map { it.jsonObject.string("columnName") }.toSet() }
  }

  private val tables: List<JsonObject> by lazy { SyncFiles.schema.getValue("tables").jsonArray.map { it.jsonObject } }

  @Test
  fun every_column_of_a_synced_table_is_listed() {
    for (table in tables) {
      val name = table["android"].text() ?: continue
      val listed = mutableSetOf("uid").apply { addAll(neverSent(table)) }
      for (group in table.getValue("groups").jsonArray) for (field in group.jsonObject.getValue("fields").jsonArray) {
        if ("embedded" in field.jsonObject) continue
        column(field.jsonObject)?.let { listed += it }
      }
      check(name, listed)
      for (child in table["embedded"]?.jsonArray.orEmpty()) {
        val key = child.jsonObject.getValue("parent_key").jsonObject["android"].text() ?: continue
        val childListed = mutableSetOf(key).apply { addAll(neverSent(child.jsonObject)) }
        child.jsonObject.getValue("element").jsonArray.mapNotNullTo(childListed) { column(it.jsonObject) }
        check(child.jsonObject.string("name"), childListed)
      }
      for (route in table["android_routes"]?.jsonArray.orEmpty()) {
        val routeListed = mutableSetOf("uid").apply { addAll(route.jsonObject.getValue("never_sent").jsonArray.map { it.jsonPrimitive.content }) }
        route.jsonObject.getValue("columns").jsonObject.values.mapTo(routeListed) { it.jsonPrimitive.content }
        check(route.jsonObject.string("table"), routeListed)
      }
    }
  }

  @Test
  fun every_table_in_room_is_synced_or_kept_here() {
    val synced = syncedTables()
    val localOnly = SyncFiles.schema.getValue("local_only").jsonObject.getValue("android").jsonArray.map { it.jsonPrimitive.content }.toSet()

    assertEquals("Tables in Sync.TABLES that schema.json doesn't list", emptyList<String>(), Sync.TABLES.filterNot { it in synced })
    assertEquals("Tables in schema.json that aren't in Sync.TABLES", emptyList<String>(), synced.filterNot { it in Sync.TABLES })
    assertEquals("Sync.LOCAL_ONLY tables that schema.json doesn't keep here", emptyList<String>(), Sync.LOCAL_ONLY.filterNot { it in localOnly })
    val bookkeeping = SyncFiles.schema.getValue("bookkeeping").jsonArray.map { it.jsonPrimitive.content }.toSet()
    assertEquals("Sync.BOOKKEEPING tables that schema.json doesn't name", emptyList<String>(), Sync.BOOKKEEPING.filterNot { it in bookkeeping })
    assertEquals("Room tables that are neither synced nor kept here", emptyList<String>(), room.keys.filterNot { it in synced || it in localOnly || it in bookkeeping }.sorted())
  }

  @Test
  fun the_phase_one_tables_sync() {
    for (name in listOf("items", "reminders", "item_history")) assertTrue("$name syncs", name in Sync.TABLES && name in syncedTables())
  }

  /** Every phone table schema.json syncs: tables, embedded children and routes. */
  private fun syncedTables(): Set<String> =
    tables.flatMap { table ->
      listOfNotNull(table["android"].text()) +
        table["embedded"]?.jsonArray.orEmpty().filter { "android" in it.jsonObject.getValue("parent_key").jsonObject }.map { it.jsonObject.string("name") } +
        table["android_routes"]?.jsonArray.orEmpty().map { it.jsonObject.string("table") }
    }.toSet()

  private fun check(table: String, listed: Set<String>) {
    val columns = room[table] ?: error("$table isn't in Room's schema")
    assertEquals("Columns of $table that schema.json doesn't list", emptyList<String>(), columns.filterNot { it in listed }.sorted())
    assertEquals("Columns schema.json names that $table doesn't have", emptyList<String>(), listed.filterNot { it in columns }.sorted())
  }

  /** The phone column a field is kept in, or null when the phone has none (it holds the value). */
  private fun column(field: JsonObject): String? =
    when (val android = field["android"]) {
      null -> field.string("name")
      is JsonNull -> null
      is JsonPrimitive -> android.content
      is JsonObject -> android["column"]?.jsonPrimitive?.content
      else -> null
    }

  private fun neverSent(node: JsonObject): List<String> = node["never_sent"]?.jsonObject?.get("android")?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

  private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

  /** A JSON string's text, or null for anything else (JSON null is a JsonPrimitive too). */
  private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
