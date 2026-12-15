package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs every case in tests/vectors/quick-capture.json, the cases the PC's LocalCaptureParser runs too, so both phones
 * and the PC read a line the same way. The file is read straight from the repo, on the JVM and the iPhone simulator.
 */
class QuickCaptureVectorsTest {
  private val fields = setOf("in", "now", "why", "empty", "hint", "kind", "title", "date", "time", "recurs", "repeatMinutes", "body", "confirmation")

  @Test
  fun every_shared_case_reads_as_expected() {
    val root = Json.parseToJsonElement(RepoFiles.text("tests/vectors/quick-capture.json")).jsonObject
    val zone = TimeZone.of(root.string("zone")!!)
    val cases = root.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 50, "The shared file should hold at least 50 cases, has ${cases.size}")

    val failures = cases.withIndex().mapNotNull { (index, case) -> check(case, root.string("now")!!, zone)?.let { "#$index \"${case.string("in")}\": $it" } }
    if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} shared cases failed:\n" + failures.joinToString("\n"))
  }

  /** What's wrong with one case, or null when it reads as expected. */
  private fun check(case: JsonObject, defaultNow: String, zone: TimeZone): String? {
    val unknown = case.keys - fields
    if (unknown.isNotEmpty()) return "unknown fields $unknown"

    // The moment is the wall clock in the file's zone, taken to an instant and back, as the PC does.
    val now = LocalDateTime.parse(case.string("now") ?: defaultNow).toInstant(zone).toLocalDateTime(zone)
    val result = QuickCapture.parse(case.string("in")!!, now)

    if (case["empty"]?.jsonPrimitive?.boolean == true) return if (result == CaptureResult.Empty) null else "expected nothing, got $result"
    case.string("hint")?.let { hint ->
      return if (result is CaptureResult.Hint && result.message == hint) null else "expected the hint \"$hint\", got $result"
    }
    if (result !is CaptureResult.Added) return "expected an item, got $result"

    val capture = result.capture
    val problems = mutableListOf<String>()
    fun expect(name: String, expected: Any?, actual: Any?) {
      if (expected != actual) problems += "$name: expected $expected, got $actual"
    }

    expect("kind", case.string("kind"), capture.kind.name)
    expect("title", case.string("title"), capture.title)
    expect("date", case.string("date")?.let(LocalDate::parse), capture.date)
    expect("time", case.string("time")?.let { LocalTime.parse(it) }, capture.time)
    expect("recurs", case.string("recurs"), capture.recurrence?.format())
    expect("repeatMinutes", case["repeatMinutes"]?.takeIf { it != JsonNull }?.jsonPrimitive?.int, capture.repeatMinutes)
    expect("body", case.string("body"), capture.body)
    case.string("confirmation")?.let { expect("confirmation", it, capture.confirmation) }
    return problems.takeIf { it.isNotEmpty() }?.joinToString("; ")
  }

  private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
