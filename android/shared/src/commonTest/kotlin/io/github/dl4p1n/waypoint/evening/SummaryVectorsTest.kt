package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.budget.SummaryMoney
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

/**
 * The morning briefing, its study window and the Sunday summary against the cases the PC runs too
 * (SummaryVectorsTests.cs). A case's regular schedule and calendar go through [Commitments] and [BriefingItems], as
 * the phones' EveningStore reads them, so the lines are held to what the PC lists and not only to their wording.
 */
class SummaryVectorsTest {
  /** The phone's zone for the cases: a calendar event's stored instant is read back in it. */
  private val zone = TimeZone.of("America/Chicago")

  @Test
  fun every_shared_case_reads_as_expected() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/evening/summary-vectors.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 7, "The shared file should hold at least 7 cases, has ${cases.size}")
    assertTrue(cases.count { "calendar" in it } >= 3, "The shared file should hold at least 3 cases with calendar events")

    for (case in cases) {
      val name = case.text("name")
      val now = LocalDateTime.parse(case.text("now")!!)
      val today = now.date
      val occurrences = case["calendar"]?.jsonArray.orEmpty().mapIndexed { index, it -> occurrence(index + 1L, it.jsonObject) }
      val items = BriefingItems.open(case.getValue("items").jsonArray.map { item(it.jsonObject) }, occurrences, today, zone)
      val classes = case.getValue("classes").jsonArray.map { it.jsonObject }
      val shifts = case.getValue("shifts").jsonArray.map { it.jsonObject }.map { WorkShift(today.minusDays(it["days_ago"]?.jsonPrimitive?.long ?: 0), it.time("start")!!, it.time("end")!!, it.getValue("commute").jsonPrimitive.int) }
      val scheduled = classes.map {
        val travel = it.getValue("travel").jsonPrimitive.int.toLong()
        BusyTime(today.atTime(it.time("start")!!).minusMinutes(travel), today.atTime(it.time("end")!!).plusMinutes(travel))
      }
      val money = SummaryMoney(case["safe_to_spend_cents"]?.jsonPrimitive?.longOrNull, case.text("stale_balances"), emptyList())
      val dayEnd = today.atTime(case.time("day_end") ?: StudyWindows.DEFAULT_DAY_END)

      val entries =
        classes.mapIndexed { index, it ->
          ScheduleEntry(index.toString(), it.text("title")!!, EventType.valueOf(it.text("type") ?: "Class"), setOf(today.dayOfWeek), it.time("start")!!, it.time("end")!!, travelMinutes = it.getValue("travel").jsonPrimitive.int)
        }
      val schedule = Commitments(entries, occurrences.mapNotNull { it.toCommitment(null) }, zone, Regex(StoredEveningCalendar.COURSE_CODE)).briefingOn(today)

      val expected = case.getValue("expected").jsonObject
      assertEquals(expected.text("briefing"), Briefing.build(now, items, schedule, money), "$name: briefing")
      if ("study" in expected) assertEquals(expected.text("study"), StudyWindows.line(now, items, StudyWindows.busy(today, scheduled, shifts, items), dayEnd), "$name: study")
      assertEquals(expected.text("week"), Briefing.buildWeek(now, items), "$name: week")
    }
  }

  private fun item(o: JsonObject) =
    ItemEntity(id = o.getValue("id").jsonPrimitive.longOrNull!!, kind = o.text("kind")!!, title = o.text("title")!!, dueDate = o.text("due"), dueTime = o.text("time"), parentItemId = o["parent"]?.jsonPrimitive?.longOrNull)

  /** A calendar event as the phone stores it: a timed one with its instants, an all-day one with the day after its last. */
  private fun occurrence(id: Long, o: JsonObject): StoredOccurrence {
    val date = LocalDate.parse(o.text("date")!!)
    val start = o.time("start")
    return StoredOccurrence(
      id = id,
      calendarId = 1,
      eventUid = "made-up-$id",
      occurrence = "",
      title = o.text("title")!!,
      group = null,
      allDay = start == null,
      start = start?.let { date.atTime(it).toInstant(zone) },
      end = o.time("end")?.let { date.atTime(it).toInstant(zone) },
      date = date,
      endDate = if (start == null) LocalDate.parse(o.text("last") ?: o.text("date")!!).plusDays(1) else null,
      location = null,
      repeats = false,
      type = EventType.valueOf(o.text("type")!!),
      done = o["done"]?.jsonPrimitive?.booleanOrNull == true,
      hidden = o["hidden"]?.jsonPrimitive?.booleanOrNull == true,
    )
  }

  private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

  private fun JsonObject.time(key: String): LocalTime? = text(key)?.let(LocalTime::parse)
}
