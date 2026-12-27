package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** "I want headphones for $80" read as the PC reads it. */
class WantRulesTest {
  @Test
  fun every_shared_case_reads_as_on_the_pc() {
    val root = Json.parseToJsonElement(RepoFiles.text("tests/vectors/want-capture.json")).jsonObject
    for (case in root.getValue("cases").jsonArray.map { it.jsonObject }) {
      val typed = case.getValue("in").jsonPrimitive.content
      val name = case.getValue("name").jsonPrimitive
      val expected = if (name.isString) Want(name.content, case.getValue("cents").jsonPrimitive.long) else null
      assertEquals(expected, WantRules.read(typed), "\"$typed\"")
    }
  }
}
