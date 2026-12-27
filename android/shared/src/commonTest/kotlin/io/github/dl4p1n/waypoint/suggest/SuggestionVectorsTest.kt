package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Runs every case in shared/suggest/vectors.json, the cases the PC's NextAction, EnergyPicks, NotNowDeclines and
 * SuggestionHabits run too (SuggestionVectorsTests.cs), so the PC and both phones suggest the same thing for the same
 * reason, pick the same thing for a short or tired stretch, and keep and learn the same.
 */
class SuggestionVectorsTest {
  private val root = Json.parseToJsonElement(RepoFiles.text("shared/suggest/vectors.json")).jsonObject

  private fun cases(name: String): List<JsonObject> = root.getValue(name).jsonArray.map { it.jsonObject }

  private fun run(name: String, atLeast: Int, fields: Set<String>, check: (JsonObject) -> String?) {
    val cases = cases(name)
    assertTrue(cases.size >= atLeast, "The shared file should hold at least $atLeast $name, has ${cases.size}")
    val failures =
      cases.withIndex().mapNotNull { (index, case) ->
        val unknown = case.keys - fields
        val wrong = if (unknown.isNotEmpty()) "unknown fields $unknown" else check(case)
        wrong?.let { "#$index \"${case.string("name")}\": $it" }
      }
    if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} shared $name failed:\n" + failures.joinToString("\n"))
  }

  @Test
  fun every_shared_pick_is_suggested_for_the_same_reason() =
    run("picks", 40, setOf("name", "now", "items", "busy", "bedtime", "skipped", "declined", "habits", "suggest", "busyLine", "fifteen", "lowEnergy")) { case ->
      val now = LocalDateTime.parse(case.string("now") ?: root.string("now")!!)
      val items = case.getValue("items").jsonArray.map { item(it.jsonObject) }
      val busy = case.array("busy").map { it.jsonObject }.map { Busy(LocalDateTime.parse(it.string("starts")!!), LocalDateTime.parse(it.string("ends")!!), it.string("label")!!) }
      val declined = case.array("declined").map { it.jsonPrimitive.content }.toSet()
      val shown =
        SuggestionCard.shown(
          items,
          now,
          skipped = case.array("skipped").map { it.jsonPrimitive.content }.toSet(),
          declined = declined,
          habits = habits(case["habits"] as? JsonObject),
          sessionGoing = false,
          bedtime = case.string("bedtime")?.let(LocalDateTime::parse),
          others = busy,
        )
      val got =
        listOf(
          "suggest" to shown.pick?.let { it.item.id to it.reason },
          "busyLine" to shown.busyLine,
          "fifteen" to EnergyPicks.pick(items, EnergyLevel.FifteenMinutes, now.date, declined)?.let { it.item.id to it.reason },
          "lowEnergy" to EnergyPicks.pick(items, EnergyLevel.LowEnergy, now.date, declined)?.let { it.item.id to it.reason },
        )
      val expected =
        listOf(
          "suggest" to pick(case.getValue("suggest")),
          "busyLine" to case.string("busyLine"),
          "fifteen" to pick(case.getValue("fifteen")),
          "lowEnergy" to pick(case.getValue("lowEnergy")),
        )
      val wrong = got.zip(expected).filter { (a, b) -> a != b }.map { (a, b) -> "${a.first}: expected ${b.second}, got ${a.second}" }
      // The row's own Start shows exactly when the card has none.
      val start = if (shown.showsStart != (shown.pick == null)) listOf("showsStart is ${shown.showsStart}") else emptyList()
      (wrong + start).takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

  @Test
  fun every_shared_skip_is_kept_the_same() =
    run("skips", 5, setOf("name", "stored", "today", "read", "add", "added")) { case ->
      val today = LocalDate.parse(case.string("today")!!)
      val read = NextAction.readSkipped(case.string("stored"), today)
      val added = NextAction.addSkipped(case.string("stored"), today, case.string("add")!!)
      mismatch("read" to (read to case.strings("read").toSet()), "added" to (added to case.string("added")))
    }

  @Test
  fun every_shared_decline_is_kept_the_same() =
    run("declines", 5, setOf("name", "stored", "now", "read", "add", "added")) { case ->
      val now = LocalDateTime.parse(case.string("now")!!)
      val read = NotNowDeclines.read(case.string("stored"), now)
      val added = NotNowDeclines.add(case.string("stored"), case.string("add")!!, now)
      mismatch("read" to (read to case.strings("read").toSet()), "added" to (added to case.string("added")))
    }

  @Test
  fun every_shared_history_teaches_the_same() =
    run("learns", 5, setOf("name", "now", "sittings", "finishes", "answers", "learned")) { case ->
      val learned =
        SuggestionHabits.learn(
          case.array("sittings").map { it.jsonObject }.map { PastSitting(kind(it.string("kind")!!), it.getValue("onSteps").jsonPrimitive.boolean, LocalDateTime.parse(it.string("endedAt")!!), it.getValue("minutes").jsonPrimitive.double) },
          case.array("finishes").map { it.jsonObject }.map { PastFinish(kind(it.string("kind")!!), LocalDate.parse(it.string("due")!!), LocalDate.parse(it.string("doneOn")!!)) },
          case.array("answers").map { it.jsonObject }.map { PastAnswer(LocalDateTime.parse(it.string("at")!!), ReminderAnswer.valueOf(it.string("answer")!!)) },
          LocalDateTime.parse(case.string("now")!!),
        )
      val expected = habits(case.getValue("learned").jsonObject)
      if (learned == expected) null else "expected $expected, got $learned"
    }

  private fun mismatch(vararg checks: Pair<String, Pair<Any?, Any?>>): String? =
    checks.filter { it.second.first != it.second.second }.map { "${it.first}: expected ${it.second.second}, got ${it.second.first}" }.takeIf { it.isNotEmpty() }?.joinToString("; ")

  private fun item(o: JsonObject): SuggestItem {
    val unknown = o.keys - setOf("id", "kind", "title", "due", "time", "end", "parent", "repeats", "done")
    check(unknown.isEmpty()) { "An item has unknown fields $unknown" }
    return SuggestItem(
      id = o.getValue("id").jsonPrimitive.long,
      kind = kind(o.string("kind")!!),
      title = o.string("title")!!,
      dueDate = o.string("due")?.let(LocalDate::parse),
      dueTime = o.string("time")?.let(LocalTime::parse),
      endTime = o.string("end")?.let(LocalTime::parse),
      done = o["done"]?.jsonPrimitive?.boolean ?: false,
      parentItemId = o["parent"]?.jsonPrimitive?.long,
      repeats = o["repeats"]?.jsonPrimitive?.boolean ?: false,
    )
  }

  private fun habits(o: JsonObject?): SuggestionHabits {
    if (o == null) return SuggestionHabits.DEFAULTS
    val unknown = o.keys - setOf("step", "task", "sitting", "day", "runsLate", "hardBlocks")
    check(unknown.isEmpty()) { "Habits have unknown fields $unknown" }
    return SuggestionHabits(
      learnedStepMinutes = o.int("step"),
      learnedTaskMinutes = o.int("task"),
      learnedSittingMinutes = o.int("sitting"),
      learnedDayMinutes = o.int("day"),
      runsLate = o.array("runsLate").map { kind(it.jsonPrimitive.content) },
      hardBlocks = o.array("hardBlocks").map { it.jsonPrimitive.int },
    )
  }

  private fun pick(expected: JsonElement): Pair<Long, String>? =
    (expected as? JsonObject)?.let { it.getValue("id").jsonPrimitive.long to it.string("why")!! }

  private fun kind(name: String): ItemKind = ItemKind.valueOf(name)

  private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun JsonObject.int(name: String): Int? = (get(name) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int

  private fun JsonObject.array(name: String): JsonArray = get(name) as? JsonArray ?: JsonArray(emptyList())

  private fun JsonObject.strings(name: String): List<String> = array(name).map { it.jsonPrimitive.content }
}
