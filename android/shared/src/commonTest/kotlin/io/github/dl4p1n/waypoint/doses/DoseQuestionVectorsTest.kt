package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs every case in tests/vectors/dose-questions.json, the cases the PC's Doses runs too, so "did I take my meds?"
 * is read and answered the same way on both.
 */
class DoseQuestionVectorsTest {
  private val root: JsonObject by lazy { Json.parseToJsonElement(RepoFiles.text("tests/vectors/dose-questions.json")).jsonObject }

  @Test
  fun every_shared_case_reads_and_answers_as_expected() {
    val cases = root.getValue("cases").jsonArray
    assertTrue(cases.size >= 30)
    // Without cases asked at their own time, about a mark made the day after its dose, the file can't tell a right
    // answer just after midnight from a wrong one.
    assertTrue(cases.count { it.jsonObject.text("now") != null && lateMark(it.jsonObject) } >= 3)
    // And without doses that aren't due every day, it can't tell "not due today" from "not marked today".
    assertTrue(cases.count { c -> (c.jsonObject["doses"] as? JsonArray).orEmpty().any { d -> d.jsonObject.text("every").let { it != null && it != "Day/1/" } } } >= 8)
    val problems =
      cases.mapIndexedNotNull { index, element ->
        val case = element.jsonObject
        val text = case.text("in")!!
        // A case's own "now" is when it's asked, so the hours around midnight are covered. Otherwise the file's.
        val now = LocalDateTime.parse(case.text("now") ?: root.text("now")!!)
        val question = Doses.parseQuestion(text)
        when {
          case["question"] is JsonNull -> if (question != null) "$index '$text': read as a question about ${question.subject}" else null
          question == null -> "$index '$text': not read as a question"
          question != DoseQuestion(case.text("subject")!!, case.getValue("asks_when").jsonPrimitive.content.toBoolean()) -> "$index '$text': read as $question"
          else -> {
            val doses = (case["doses"] ?: root.getValue("doses")).jsonArray.mapIndexed { i, d -> dose(i + 1L, d.jsonObject, now) }
            val reply = Doses.reply(text, doses, now)
            val expected = case.text("reply")
            if (reply != expected) "$index '$text': answered $reply, not $expected" else null
          }
        }
      }
    assertEquals(emptyList<String>(), problems)
  }

  private fun dose(id: Long, json: JsonObject, now: LocalDateTime): DoseRecord {
    // The day it is waiting on is tomorrow, and it repeats every day, unless the case says otherwise.
    val due = json.text("due") ?: now.date.plusDays(1).toString()
    val item = ItemEntity(id = id, kind = "Reminder", title = json.text("title")!!, dueDate = due, dueTime = json.text("time"), recurrence = json.text("every") ?: "Day/1/", dose = true)
    val taken = (json["taken"] as JsonArray).map { t -> DoseTaken(LocalDate.parse(t.jsonObject.text("due_on")!!), LocalDateTime.parse(t.jsonObject.text("taken_at")!!)) }
    return DoseRecord(item, taken)
  }

  private fun lateMark(case: JsonObject): Boolean =
    (case["doses"] as? JsonArray).orEmpty().any { d -> (d.jsonObject["taken"] as JsonArray).any { t -> !t.jsonObject.text("taken_at")!!.startsWith(t.jsonObject.text("due_on")!!) } }

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
