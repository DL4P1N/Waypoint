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
    val now = LocalDateTime.parse(root.text("now")!!)
    val cases = root.getValue("cases").jsonArray
    assertTrue(cases.size >= 12)
    val problems =
      cases.mapIndexedNotNull { index, element ->
        val case = element.jsonObject
        val text = case.text("in")!!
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
    val item = ItemEntity(id = id, kind = "Reminder", title = json.text("title")!!, dueDate = now.date.plusDays(1).toString(), recurrence = "Day/1/", dose = true)
    val taken = (json["taken"] as JsonArray).map { t -> DoseTaken(LocalDate.parse(t.jsonObject.text("due_on")!!), LocalDateTime.parse(t.jsonObject.text("taken_at")!!)) }
    return DoseRecord(item, taken)
  }

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
