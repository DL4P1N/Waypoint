package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.data.itemKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Calendar events as To do rows, for both phones, over the cases the PC runs too (todo-vectors.json). Made-up events. */
class CalendarTodoTest {
  private val zone = TimeZone.of("America/Chicago")

  private fun event(type: EventType, date: LocalDate, start: String? = null, end: String? = null, endDate: LocalDate? = null, done: Boolean = false, group: String? = null, title: String = "Made-up event") =
    StoredOccurrence(
      id = 7, calendarId = 3, eventUid = "made-up", occurrence = "", title = title, group = group, allDay = start == null,
      start = start?.let(Instant::parse), end = end?.let(Instant::parse), date = date, endDate = endDate, location = null, repeats = false, type = type, done = done,
    )

  @Test
  fun every_shared_case_is_on_to_do_on_the_day_it_says() {
    val root = SharedFiles.json.parseToJsonElement(SharedFiles.text("tests/todo-vectors.json")).jsonObject
    val today = LocalDate.parse(root.getValue("today").jsonPrimitive.content)
    fun JsonObject.day(name: String) = this[name]?.jsonPrimitive?.contentOrNull?.let(LocalDate::parse)
    val cases = root.getValue("cases").jsonArray.map { it.jsonObject }
    val shown = cases.associate { case ->
      val made = event(EventType.valueOf(case.getValue("type").jsonPrimitive.content), case.day("date")!!, endDate = case.day("endDate"), done = case["done"]?.jsonPrimitive?.boolean == true)
      case.getValue("id").jsonPrimitive.content to CalendarTodo.rows(listOf(made), today, zone).map { it.date }
    }
    assertEquals(cases.associate { it.getValue("id").jsonPrimitive.content to listOfNotNull(it.day("shows")) }, shown)
  }

  @Test
  fun a_row_is_the_event_with_its_own_type_name_and_a_negative_id() {
    val day = LocalDate(2026, 12, 9)
    // 2 PM to 3 PM in Chicago.
    val row = CalendarTodo.rows(listOf(event(EventType.Appointment, day, "2026-12-09T20:00:00Z", "2026-12-09T21:00:00Z", group = "CS 220 - Made-up term", title = "Office hours")), day, zone).single()
    assertEquals(listOf<Any?>("Appointment", 3L, "CS 220", day), listOf(row.typeName, row.calendarId, row.course, row.lastDay))
    val item = row.toItem()
    assertEquals(-7L, item.id)
    assertEquals(7L, CalendarTodo.occurrenceId(item.id))
    assertEquals(listOf<Any?>("Office hours", ItemKind.Event, day, LocalTime(14, 0), LocalTime(15, 0)), listOf(item.title, item.itemKind, item.dueOn, item.dueAt, item.endsAt))
  }
}
