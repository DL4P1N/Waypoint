package io.github.dl4p1n.waypoint.core

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Runs every case in tests/vectors/quick-capture.json, the cases the PC's LocalCaptureParser runs too, so both read a
 * line the same way. The file sits at the repo root, outside android/, and is read from there.
 */
class QuickCaptureVectorsTest {
  private val fields = setOf("in", "now", "why", "empty", "hint", "kind", "title", "date", "time", "recurs", "repeatMinutes", "body", "confirmation")

  @Test
  fun every_shared_case_reads_as_expected() {
    val file = vectorsFile()
    @Suppress("UNCHECKED_CAST")
    val root = Json(file.readText(Charsets.UTF_8)).read() as Map<String, Any?>
    val zone = ZoneId.of(root["zone"] as String)

    @Suppress("UNCHECKED_CAST")
    val cases = root["cases"] as List<Map<String, Any?>>
    assertTrue("The shared file should hold at least 50 cases, has ${cases.size}", cases.size >= 50)

    val failures = cases.withIndex().mapNotNull { (index, case) -> check(case, root["now"] as String, zone)?.let { "#$index \"${case["in"]}\": $it" } }
    if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} shared cases failed:\n" + failures.joinToString("\n"))
  }

  /** What's wrong with one case, or null when it reads as expected. */
  private fun check(case: Map<String, Any?>, defaultNow: String, zone: ZoneId): String? {
    val unknown = case.keys - fields
    if (unknown.isNotEmpty()) return "unknown fields $unknown"

    // The moment is the wall clock in the file's zone, taken to an instant and back, as the PC does.
    val now = LocalDateTime.parse((case["now"] as String?) ?: defaultNow).atZone(zone).toInstant().atZone(zone).toLocalDateTime()
    val result = QuickCapture.parse(case["in"] as String, now)

    if (case["empty"] == true) return if (result == CaptureResult.Empty) null else "expected nothing, got $result"
    case["hint"]?.let { hint ->
      return if (result is CaptureResult.Hint && result.message == hint) null else "expected the hint \"$hint\", got $result"
    }
    if (result !is CaptureResult.Added) return "expected an item, got $result"

    val capture = result.capture
    val problems = mutableListOf<String>()
    fun expect(name: String, expected: Any?, actual: Any?) {
      if (expected != actual) problems += "$name: expected $expected, got $actual"
    }

    expect("kind", case["kind"], capture.kind.name)
    expect("title", case["title"], capture.title)
    expect("date", (case["date"] as String?)?.let(LocalDate::parse), capture.date)
    expect("time", (case["time"] as String?)?.let(LocalTime::parse), capture.time)
    expect("recurs", case["recurs"], capture.recurrence?.format())
    expect("repeatMinutes", (case["repeatMinutes"] as Long?)?.toInt(), capture.repeatMinutes)
    expect("body", case["body"], capture.body)
    case["confirmation"]?.let { expect("confirmation", it, capture.confirmation) }
    return problems.takeIf { it.isNotEmpty() }?.joinToString("; ")
  }

  /** The repo's tests/vectors file, found by walking up from where the tests run, which is android/app. */
  private fun vectorsFile(): File {
    var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (dir != null) {
      val candidate = File(dir, "tests/vectors/quick-capture.json")
      if (candidate.isFile) return candidate
      dir = dir.parentFile
    }
    throw AssertionError("Couldn't find tests/vectors/quick-capture.json above ${System.getProperty("user.dir")}")
  }

  /**
   * Just enough JSON for the vectors file: objects, arrays, strings, whole numbers, true, false and null. The logic
   * tests run without Android, so org.json isn't there, and this keeps the app free of a new dependency.
   */
  private class Json(private val text: String) {
    private var at = 0

    fun read(): Any? {
      val value = value()
      space()
      if (at != text.length) error("Unexpected text at $at")
      return value
    }

    private fun value(): Any? {
      space()
      return when (val c = text[at]) {
        '{' -> obj()
        '[' -> array()
        '"' -> string()
        't' -> word("true", true)
        'f' -> word("false", false)
        'n' -> word("null", null)
        else -> if (c == '-' || c.isDigit()) number() else error("Unexpected '$c' at $at")
      }
    }

    private fun obj(): Map<String, Any?> {
      val map = LinkedHashMap<String, Any?>()
      at++
      space()
      if (text[at] == '}') return map.also { at++ }
      while (true) {
        space()
        val key = string()
        space()
        expectChar(':')
        map[key] = value()
        space()
        if (text[at++] == '}') return map
        if (text[at - 1] != ',') error("Expected , or } at ${at - 1}")
      }
    }

    private fun array(): List<Any?> {
      val list = mutableListOf<Any?>()
      at++
      space()
      if (text[at] == ']') return list.also { at++ }
      while (true) {
        list += value()
        space()
        if (text[at++] == ']') return list
        if (text[at - 1] != ',') error("Expected , or ] at ${at - 1}")
      }
    }

    private fun string(): String {
      expectChar('"')
      val out = StringBuilder()
      while (true) {
        when (val c = text[at++]) {
          '"' -> return out.toString()
          '\\' ->
            when (val e = text[at++]) {
              'n' -> out.append('\n')
              't' -> out.append('\t')
              'r' -> out.append('\r')
              'b' -> out.append('\b')
              'f' -> out.append('\u000C')
              'u' -> out.append(text.substring(at, at + 4).toInt(16).toChar()).also { at += 4 }
              else -> out.append(e)
            }
          else -> out.append(c)
        }
      }
    }

    private fun number(): Long {
      val start = at
      if (text[at] == '-') at++
      while (at < text.length && text[at].isDigit()) at++
      return text.substring(start, at).toLong()
    }

    private fun word(word: String, value: Any?): Any? {
      if (!text.startsWith(word, at)) error("Unexpected text at $at")
      at += word.length
      return value
    }

    private fun expectChar(c: Char) {
      if (text[at] != c) error("Expected '$c' at $at")
      at++
    }

    private fun space() {
      while (at < text.length && text[at].isWhitespace()) at++
    }
  }
}
