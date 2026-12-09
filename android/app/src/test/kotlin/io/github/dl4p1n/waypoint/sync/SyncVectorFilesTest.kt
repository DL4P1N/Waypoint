package io.github.dl4p1n.waypoint.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

    assertTrue("No vector files on the test classpath", found.size > 5)
    found.forEach { SyncFiles.load(it) }
    assertEquals("Vector files in no set", emptyList<String>(), found.filterNot { it in known })
  }

  @Test
  fun every_set_has_its_cases() {
    val atLeast = mapOf("hlc" to 20, "wire" to 30, "merge" to 40, "crypto" to 5, "qr" to 30, "session" to 40)
    for ((set, least) in atLeast) {
      val cases = SyncFiles.cases(set)
      assertTrue("$set has ${cases.size} cases", cases.size >= least)
      assertEquals("$set ids are unique", cases.size, cases.map { it.file to it.id }.distinct().size)
    }
  }

  @Test
  fun every_merge_case_has_its_parts() {
    for (case in SyncFiles.cases("merge")) {
      for (part in listOf("here", "device", "peer", "now", "clock", "local", "incoming", "expect")) assertTrue("$case has no $part", part in case.json)
      val expect = case.json.getValue("expect").jsonObject
      for (part in listOf("records", "held", "send_back", "written", "clock")) assertTrue("$case expects no $part", part in expect)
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
      assertTrue(where, stamp.matches(record.string("born")))
      val gone = record["gone"]
      if (gone is JsonPrimitive && gone.isString) {
        assertTrue(where, stamp.matches(gone.content))
        assertTrue("$where: a deleted record has no groups", "g" !in record)
        continue
      }
      val groups = table.getValue("groups").jsonArray.associate { g -> g.jsonObject.string("name") to g.jsonObject.getValue("fields").jsonArray.map { it.jsonObject.string("name") }.toSet() }
      for ((name, group) in record.getValue("g").jsonObject) {
        val fields = groups[name] ?: error("$where: $name isn't a group of ${record.string("t")}")
        assertTrue(where, stamp.matches(group.jsonObject.string("s")))
        for (field in group.jsonObject.getValue("v").jsonObject.keys) assertTrue("$where: $field isn't in the $name group", field in fields)
      }
    }
    assertTrue("Only $seen records were found", seen > 100)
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
