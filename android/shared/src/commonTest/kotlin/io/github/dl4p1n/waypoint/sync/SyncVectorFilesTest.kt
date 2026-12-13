package io.github.dl4p1n.waypoint.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/**
 * The vector files themselves, checked on every run: they all load, every file belongs to a set, and every record in
 * them fits sync/schema.json. This stays on while the sets themselves are pending.
 */
class SyncVectorFilesTest {
  private val stamp = Regex("^[0-9]{13}-[0-9a-f]{4}-[0-9a-f]{8}$")

  @Test
  fun every_file_loads_and_belongs_to_a_set() {
    val known = SyncFiles.sets.keys.flatMap { SyncFiles.files(it) }.toSet()
    val found = SyncFiles.listJson("vectors")

    assertTrue(found.size > 5, "No vector files on the test classpath")
    found.forEach { SyncFiles.load(it) }
    assertEquals(emptyList<String>(), found.filterNot { it in known }, "Vector files in no set")
  }

  @Test
  fun every_set_has_its_cases() {
    val atLeast = mapOf("hlc" to 20, "wire" to 30, "merge" to 40, "crypto" to 5, "qr" to 30, "session" to 40)
    for ((set, least) in atLeast) {
      val cases = SyncFiles.cases(set)
      assertTrue(cases.size >= least, "$set has ${cases.size} cases")
      assertEquals(cases.size, cases.map { it.file to it.id }.distinct().size, "$set ids are unique")
    }
  }

  @Test
  fun every_merge_case_has_its_parts() {
    for (case in SyncFiles.cases("merge")) {
      for (part in listOf("here", "device", "peer", "now", "clock", "local", "incoming", "expect")) assertTrue(part in case.json, "$case has no $part")
      val expect = case.json.getValue("expect").jsonObject
      for (part in listOf("records", "held", "send_back", "written", "clock")) assertTrue(part in expect, "$case expects no $part")
    }
  }

  @Test
  fun every_record_fits_the_schema() {
    val tables = SyncFiles.schema.getValue("tables").jsonArray.associate { it.jsonObject.string("name") to it.jsonObject }
    var seen = 0
    for (set in SyncFiles.sets.keys) for (file in SyncFiles.files(set)) for (record in records(SyncFiles.load(file))) {
      seen++
      val where = "$file ${record.string("t")}/${record.string("u")}"
      val table = tables[record.string("t")] ?: error("$where: no such table in schema.json")
      assertTrue(stamp.matches(record.string("born")), where)
      val gone = record["gone"]
      if (gone is JsonPrimitive && gone.isString) {
        assertTrue(stamp.matches(gone.content), where)
        assertTrue("g" !in record, "$where: a deleted record has no groups")
        continue
      }
      val groups = table.getValue("groups").jsonArray.associate { g -> g.jsonObject.string("name") to g.jsonObject.getValue("fields").jsonArray.map { it.jsonObject.string("name") }.toSet() }
      for ((name, group) in record.getValue("g").jsonObject) {
        val fields = groups[name] ?: error("$where: $name isn't a group of ${record.string("t")}")
        assertTrue(stamp.matches(group.jsonObject.string("s")), where)
        for (field in group.jsonObject.getValue("v").jsonObject.keys) assertTrue(field in fields, "$where: $field isn't in the $name group")
      }
    }
    assertTrue(seen > 100, "Only $seen records were found")
  }

  private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

  /** Every JSON object with t, u and born, at any depth. */
  private fun records(node: JsonElement): List<JsonObject> =
    when (node) {
      is JsonObject -> if ("t" in node && "u" in node && "born" in node) listOf(node) else node.values.flatMap { records(it) }
      is JsonArray -> node.flatMap { records(it) }
      else -> emptyList()
    }
}
