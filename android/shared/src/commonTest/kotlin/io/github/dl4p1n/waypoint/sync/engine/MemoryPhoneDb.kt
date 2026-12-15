package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.SyncFiles
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** sync/schema.json, read once for the phone-side tests. */
object VectorSchema {
  val schema: SyncSchema by lazy { SyncSchema(SyncFiles.schema) }
}

/** The phone's tables as plain maps, shaped by Room's exported schema, for the codec in tests. */
class MemoryPhoneDb : PhoneDb {
  private val tables = LinkedHashMap<String, MutableList<MutableMap<String, Any?>>>()
  private val ids = HashMap<String, Long>()

  override suspend fun select(table: String, where: Map<String, Any?>) = selectNow(table, where)

  fun selectNow(table: String, where: Map<String, Any?>): List<Map<String, Any?>> = rows(table).filter { row -> where.all { (c, v) -> same(row[c], v) } }.map { LinkedHashMap(it) }

  override suspend fun insert(table: String, values: Map<String, Any?>): Long = insertNow(table, values)

  fun insertNow(table: String, values: Map<String, Any?>): Long {
    val row = LinkedHashMap<String, Any?>()
    for (c in columnsNow(table)) row[c.name] = c.default?.let(::defaultValue)
    for ((k, v) in values) row[k] = plain(v)
    if ("id" in row && autoId(table)) {
      val id = (row["id"] as Long?)?.takeIf { it != 0L } ?: ((ids[table] ?: 0L) + 1)
      row["id"] = id
      ids[table] = maxOf(ids[table] ?: 0L, id)
    }
    rows(table) += row
    return row["id"] as Long? ?: rows(table).size.toLong()
  }

  override suspend fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>) {
    for (row in rows(table)) if (where.all { (c, v) -> same(row[c], v) }) for ((k, v) in values) row[k] = plain(v)
  }

  override suspend fun delete(table: String, where: Map<String, Any?>) = deleteNow(table, where)

  fun deleteNow(table: String, where: Map<String, Any?>) {
    rows(table).removeAll { row -> where.all { (c, v) -> same(row[c], v) } }
  }

  override suspend fun replace(table: String, values: Map<String, Any?>) = replaceNow(table, values)

  fun replaceNow(table: String, values: Map<String, Any?>) {
    val key = primaryKey(table)
    deleteNow(table, key.associateWith { values[it] })
    insertNow(table, values)
  }

  override suspend fun savepoint(block: suspend () -> Unit) {
    val tablesBefore = tables.mapValues { (_, rows) -> rows.map { LinkedHashMap(it) } }
    val idsBefore = HashMap(ids)
    try {
      block()
    } catch (e: Throwable) {
      tables.clear()
      for ((name, rows) in tablesBefore) tables[name] = rows.toMutableList<MutableMap<String, Any?>>()
      ids.clear()
      ids.putAll(idsBefore)
      throw e
    }
  }

  override suspend fun columns(table: String): List<PhoneColumn> = columnsNow(table)

  private fun columnsNow(table: String): List<PhoneColumn> =
    entity(table).getValue("fields").jsonArray.map {
      val f = it.jsonObject
      PhoneColumn(f.text("columnName")!!, f.text("affinity")!!, f["notNull"]?.jsonPrimitive?.booleanOrNull == true, f.text("defaultValue"))
    }

  fun rows(table: String): MutableList<MutableMap<String, Any?>> = tables.getOrPut(table) { ArrayList() }

  private fun primaryKey(table: String) = entity(table).getValue("primaryKey").jsonObject.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }

  private fun autoId(table: String) = entity(table).getValue("primaryKey").jsonObject["autoGenerate"]?.jsonPrimitive?.booleanOrNull == true

  private fun entity(table: String): JsonObject = ROOM[table] ?: error("$table isn't in Room's schema")

  private fun same(a: Any?, b: Any?) = plain(a) == plain(b)

  private fun defaultValue(sql: String): Any? = sql.trim('\'').let { it.toLongOrNull() ?: if (sql.startsWith("'")) it else null }

  companion object {
    /** Room's exported schema of the database as it is now, in the shared module's schemas folder. */
    val ROOM: Map<String, JsonObject> by lazy {
      Json.parseToJsonElement(RepoFiles.text("android/shared/schemas/io.github.dl4p1n.waypoint.data.WaypointDatabase/${WaypointDatabase.VERSION}.json"))
        .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.associate { it.jsonObject.text("tableName")!! to it.jsonObject }
    }

    fun plain(v: Any?): Any? =
      when (v) {
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Boolean -> if (v) 1L else 0L
        is Float -> v.toDouble()
        else -> v
      }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  }
}

/** A map's entries in key order, written as a sorted map would print them, so two maps compare as text. */
fun sortedText(map: Map<String, Any?>): String = map.entries.sortedBy { it.key }.joinToString(", ", "{", "}") { "${it.key}=${it.value}" }
