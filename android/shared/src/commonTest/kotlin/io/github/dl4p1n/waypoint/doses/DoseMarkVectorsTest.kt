package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.testing.RepoFiles
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs every case in tests/vectors/dose-marks.json on a real database: which day's dose a Took it is kept for, what it
 * says, and what "did I take it?" answers afterwards. The PC's TakeDose runs the same cases, so a dose marked around
 * midnight is kept for the same day on both.
 */
class DoseMarkVectorsTest {
  private val cases by lazy { Json.parseToJsonElement(RepoFiles.text("tests/vectors/dose-marks.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject } }

  @Test
  fun the_file_covers_early_and_late_marks_cards_and_questions() {
    val steps = cases.flatMap { it.getValue("steps").jsonArray }.map { it.jsonObject }
    assertTrue(steps.count { "for tomorrow's dose" in it.text("reply")!! } >= 5)
    assertTrue(steps.count { "for yesterday's dose" in it.text("reply")!! } >= 3)
    assertTrue(steps.count { it.text("do") == "card" } >= 3)
    assertTrue(steps.count { it.text("do") == "ask" } >= 10)
  }

  @Test
  fun every_shared_case_keeps_and_says_what_it_should() {
    if (databaseTestPlace() == null) return
    assertEquals(emptyList<String>(), cases.flatMap(::problems))
  }

  /** One case on a database of its own, with a clock its steps move. Returns what went wrong, each named by its step. */
  private fun problems(case: JsonObject): List<String> {
    val db = inMemoryWaypointDatabaseBuilder(databaseTestPlace()!!).build()
    val dose = case.getValue("dose").jsonObject
    var now = LocalDateTime(LocalDate.parse(dose.text("first")!!), LocalTime(0, 0))
    val wrong = mutableListOf<String>()
    try {
      val todo = TodoStore(db) { now }
      val doses = DoseStore(db, { now }, todo)
      runBlocking {
        val id =
          todo.add(ItemEntity(kind = "Reminder", title = dose.text("title")!!, dueDate = dose.text("first"), dueTime = dose.text("time"), recurrence = dose.text("every"), dose = true)).id
        case.getValue("steps").jsonArray.map { it.jsonObject }.forEachIndexed { index, step ->
          now = LocalDateTime.parse(step.text("at")!!)
          val where = "${case.text("name")}, step ${index + 1} at $now"
          // Both phones do this before they read or answer a dose, so a day that's over has moved on first.
          doses.catchUp()
          var recorded: Boolean? = null
          val reply =
            when (step.text("do")) {
              "took" -> doses.take(id)!!.also { recorded = it.recorded }.text
              "card" -> {
                val answer =
                  when (step.text("answer")) {
                    "took" -> DoseAnswer.Took
                    "skip" -> DoseAnswer.Skip
                    else -> DoseAnswer.NotNow
                  }
                doses.answer(id, LocalDate.parse(step.text("day")!!), answer, followUp = false)
              }
              else -> doses.reply(step.text("text")!!)
            }
          if (reply != step.text("reply")) wrong += "$where: said \"$reply\", not \"${step.text("reply")}\""
          (step["recorded"] as? JsonPrimitive)?.let { if (it.boolean != recorded) wrong += "$where: recorded $recorded" }
          step.text("due")?.let { due -> todo.find(id)!!.dueDate.let { if (it != due) wrong += "$where: waiting on $it, not $due" } }
          (step["taken"] as? JsonObject)?.let { taken ->
            val kept = doses.taken(id).sortedBy { it.dueOn }.joinToString(" ") { "${it.dueOn}=${stamp(it.takenAt)}" }
            val expected = taken.entries.joinToString(" ") { "${it.key}=${it.value.jsonPrimitive.content}" }
            if (kept != expected) wrong += "$where: kept $kept, not $expected"
          }
          (step["history"] as? JsonObject)?.let { history ->
            val logged =
              db.history().forItem(id).filter { it.action == HistoryAction.DONE || it.action == HistoryAction.PAST }.sortedBy { it.dueDate }.joinToString(" ") { "${it.dueDate}=${it.action}" }
            val expected = history.entries.joinToString(" ") { "${it.key}=${it.value.jsonPrimitive.content}" }
            if (logged != expected) wrong += "$where: History has $logged, not $expected"
          }
          step["reminders"]?.jsonArray?.let { reminders ->
            val set = db.reminders().forItem(id).map { it.remindAt }.sorted().joinToString(" ")
            val expected = reminders.joinToString(" ") { it.jsonPrimitive.content }
            if (set != expected) wrong += "$where: reminds at $set, not $expected"
          }
        }
      }
    } finally {
      db.close()
    }
    return wrong
  }

  /** A moment as the file writes it, with its seconds. */
  private fun stamp(at: LocalDateTime): String = "${at.date}T${at.hour.toString().padStart(2, '0')}:${at.minute.toString().padStart(2, '0')}:${at.second.toString().padStart(2, '0')}"

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
