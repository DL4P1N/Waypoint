package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.budget.SummaryMoney
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

/** The morning briefing, its study window and the Sunday summary against the cases the PC runs too (SummaryVectorsTests.cs). */
class SummaryVectorsTest {
  @Test
  fun every_shared_case_reads_as_expected() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/evening/summary-vectors.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 7, "The shared file should hold at least 7 cases, has ${cases.size}")

    for (case in cases) {
      val name = case.text("name")
      val now = LocalDateTime.parse(case.text("now")!!)
      val today = now.date
      val items = case.getValue("items").jsonArray.map { item(it.jsonObject) }
      val classes = case.getValue("classes").jsonArray.map { it.jsonObject }
      val shifts = case.getValue("shifts").jsonArray.map { it.jsonObject }.map { WorkShift(today.minusDays(it["days_ago"]?.jsonPrimitive?.long ?: 0), it.time("start")!!, it.time("end")!!, it.getValue("commute").jsonPrimitive.int) }
      val scheduled = classes.map {
        val travel = it.getValue("travel").jsonPrimitive.int.toLong()
        BusyTime(today.atTime(it.time("start")!!).minusMinutes(travel), today.atTime(it.time("end")!!).plusMinutes(travel))
      }
      val money = SummaryMoney(case["safe_to_spend_cents"]?.jsonPrimitive?.longOrNull, case.text("stale_balances"), emptyList())
      val dayEnd = today.atTime(case.time("day_end") ?: StudyWindows.DEFAULT_DAY_END)

      val expected = case.getValue("expected").jsonObject
      assertEquals(expected.text("briefing"), Briefing.build(now, items, classes.map { BriefingClass(it.text("title")!!, it.time("start")!!, EventType.valueOf(it.text("type") ?: "Class")) }, money), "$name: briefing")
      assertEquals(expected.text("study"), StudyWindows.line(now, items, StudyWindows.busy(today, scheduled, shifts, items), dayEnd), "$name: study")
      assertEquals(expected.text("week"), Briefing.buildWeek(now, items), "$name: week")
    }
  }

  private fun item(o: JsonObject) =
    ItemEntity(id = o.getValue("id").jsonPrimitive.longOrNull!!, kind = o.text("kind")!!, title = o.text("title")!!, dueDate = o.text("due"), dueTime = o.text("time"), parentItemId = o["parent"]?.jsonPrimitive?.longOrNull)

  private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

  private fun JsonObject.time(key: String): LocalTime? = text(key)?.let(LocalTime::parse)
}
