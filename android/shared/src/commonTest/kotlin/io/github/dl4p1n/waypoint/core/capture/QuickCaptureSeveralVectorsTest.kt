package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs every case in tests/vectors/quick-capture-several.json, the cases the PC's LocalCaptureExtras.ReadApart runs
 * too, so both phones and the PC cut a line that holds several things in the same places, or leave it whole.
 */
class QuickCaptureSeveralVectorsTest {
  private val fields = setOf("in", "now", "why", "items", "one", "kept", "maybe")

  @Test
  fun every_shared_case_is_cut_as_expected() {
    val root = Json.parseToJsonElement(RepoFiles.text("tests/vectors/quick-capture-several.json")).jsonObject
    val cases = root.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 30, "The shared file should hold at least 30 cases, has ${cases.size}")

    val failures = cases.withIndex().mapNotNull { (index, case) -> check(case, root.string("now")!!)?.let { "#$index \"${case.string("in")}\": $it" } }
    if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} shared cases failed:\n" + failures.joinToString("\n"))
  }

  /** What's wrong with one case, or null when it reads as expected. */
  private fun check(case: JsonObject, defaultNow: String): String? {
    val unknown = case.keys - fields
    if (unknown.isNotEmpty()) return "unknown fields $unknown"

    val now = LocalDateTime.parse(case.string("now") ?: defaultNow)
    val typed = case.string("in")!!
    val read = QuickCapture.parseApart(typed, now)?.map(::line)
    val expected = if (case["one"]?.jsonPrimitive?.boolean == true) null else case.getValue("items").jsonArray.map { it.jsonPrimitive.content }
    if (read != expected) return "expected $expected, got $read"

    val kept = case.string("kept") ?: return null
    val whole = QuickCapture.parseWhole(typed, now) as? CaptureResult.Added ?: return "kept whole, nothing was added"
    if (line(whole.capture) != kept) return "kept whole, expected $kept, got ${line(whole.capture)}"
    val maybe = if (case["maybe"]?.jsonPrimitive?.boolean == true) CaptureWords.MAYBE_SEVERAL else null
    return if (whole.more == maybe) null else "expected ${maybe ?: "nothing"} to be said, got ${whole.more}"
  }

  private fun line(it: Capture) = "${it.kind.name}: ${it.title} (${it.date}${it.time?.let { time -> " $time" } ?: ""})"

  private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
