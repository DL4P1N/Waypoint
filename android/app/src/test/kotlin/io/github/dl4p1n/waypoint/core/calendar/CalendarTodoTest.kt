package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import java.io.File
import java.time.LocalDate
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toKotlinLocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calendar events on To do (plan 2.6); the Week page's gathering is tested with the shared WeekSources. Made-up data; Dec 9 2026 is a Wednesday. */
class CalendarTodoTest {
  private val zone = ZoneId.of("America/Chicago")
  private val today = LocalDate.of(2026, 12, 9)

  private fun stored(id: Long, title: String, type: EventType, date: LocalDate, start: LocalTime? = LocalTime.of(10, 0), repeats: Boolean = false, done: Boolean = false) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = start == null,
      start = start?.let { LocalDateTime.of(date, it).atZone(zone).toInstant().toKotlinInstant() },
      end = start?.let { LocalDateTime.of(date, it).plusHours(1).atZone(zone).toInstant().toKotlinInstant() },
      date = date.toKotlinLocalDate(), endDate = null, location = null, repeats = repeats, type = type, done = done,
    )

  @Test
  fun the_rows_turn_over_at_midnight_without_a_database_write() = runTest(UnconfinedTestDispatcher()) {
    val days = MutableStateFlow(today)
    val windows = ArrayList<Pair<LocalDate, LocalDate>>()
    // Tomorrow's appointment and today's: both show today; once the day turns, only tomorrow's (now today's) is left.
    val stored = listOf(stored(1, "Dentist", EventType.Appointment, today.plusDays(1)), stored(2, "Haircut", EventType.Appointment, today))
    val seen = ArrayList<List<String>>()
    val job = launch {
      CalendarTodo.rowsByDay(days, { first, last -> windows += first to last; flowOf(stored) }, zone).collect { rows -> seen += rows.map { it.title } }
    }
    days.value = today.plusDays(1)
    job.cancel()
    assertEquals(listOf(listOf("Dentist", "Haircut"), listOf("Dentist")), seen)
    assertEquals(listOf(today.minusDays(30) to today.plusDays(15), today.minusDays(29) to today.plusDays(16)), windows)
  }

  @Test
  fun events_show_by_type_and_each_repeat_is_its_own_row() {
    val rows = CalendarTodo.rows(
      listOf(
        stored(1, "Paper 2", EventType.Deadline, today.plusDays(5), LocalTime.of(23, 59)),
        stored(2, "Old form", EventType.Deadline, today.minusDays(2)),
        stored(3, "Old form done", EventType.Deadline, today.minusDays(2), done = true),
        stored(4, "Chem test", EventType.Exam, today.plusDays(14)),
        stored(5, "Far exam", EventType.Exam, today.plusDays(15)),
        stored(6, "Dentist", EventType.Appointment, today.plusDays(1)),
        stored(7, "Party", EventType.Event, today.plusDays(2)),
        stored(8, "CS 220 Lecture", EventType.Class, today),
        stored(9, "Opening", EventType.Shift, today),
        stored(10, "Team meeting", EventType.Event, today, repeats = true),
        stored(11, "Holiday", EventType.Event, today, start = null),
        stored(12, "Team meeting", EventType.Event, today.plusDays(7), repeats = true),
        stored(13, "CS 220 Lecture", EventType.Class, today.plusDays(2), repeats = true),
        stored(14, "Weekly quiz", EventType.Deadline, today.plusDays(3), repeats = true),
      ),
      today,
      zone,
    )
    assertEquals(listOf("Paper 2", "Old form", "Chem test", "Dentist", "Team meeting", "Holiday", "Weekly quiz"), rows.map { it.title })
    assertTrue(rows.all { it.id < 0 })
    assertEquals(ItemKind.Deadline, rows[0].kind)
    assertEquals(LocalTime.of(23, 59), rows[0].dueTime)
    assertEquals(ItemKind.Exam, rows[2].kind)
    assertEquals(ItemKind.Event, rows[3].kind)
    assertEquals(LocalTime.of(11, 0), rows[3].endTime)
    assertEquals(null, rows[5].dueTime)
    assertEquals(10L, CalendarTodo.occurrenceId(rows[4]))
    assertEquals(6L, CalendarTodo.occurrenceId(rows[3]))
  }

  /** shared/calendar/tests/todo-vectors.json, which the PC's GetOpenItems runs too. The file is read from the repo root, outside android/. */
  @Test
  fun every_shared_case_is_on_to_do_on_the_day_it_says() {
    val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "shared/calendar/tests/todo-vectors.json") }.first { it.exists() }
    val root = Json.parseToJsonElement(file.readText()).jsonObject
    val day = LocalDate.parse(root.getValue("today").jsonPrimitive.content)
    fun JsonObject.day(name: String) = this[name]?.jsonPrimitive?.contentOrNull?.let(LocalDate::parse)

    for (case in root.getValue("cases").jsonArray.map { it.jsonObject }) {
      val event =
        stored(1, "Made-up event", EventType.valueOf(case.getValue("type").jsonPrimitive.content), case.day("date")!!, start = null, done = case["done"]?.jsonPrimitive?.boolean == true)
          .copy(endDate = case.day("endDate")?.toKotlinLocalDate())
      assertEquals(case.getValue("id").jsonPrimitive.content, listOfNotNull(case.day("shows")), CalendarTodo.rows(listOf(event), day, zone).map { it.dueDate })
    }
  }

  @Test
  fun an_event_of_several_days_is_one_row_under_today_until_its_last_day() {
    // Monday Dec 7 to Thursday Dec 10: its end date is the 11th.
    fun trip(type: EventType, done: Boolean = false) =
      stored(1, "Made-up trip", type, LocalDate.of(2026, 12, 7), start = null, done = done).copy(endDate = LocalDate.of(2026, 12, 11).toKotlinLocalDate())
    fun dueOn(type: EventType, day: Int, done: Boolean = false) = CalendarTodo.rows(listOf(trip(type, done)), LocalDate.of(2026, 12, day), zone).map { it.dueDate?.dayOfMonth }

    for (type in listOf(EventType.Event, EventType.Appointment)) {
      assertEquals(listOf(emptyList(), listOf(7), listOf(7)), listOf(5, 6, 7).map { dueOn(type, it) })
      assertEquals(listOf(listOf(8), listOf(9), listOf(10), emptyList()), listOf(8, 9, 10, 11).map { dueOn(type, it) })
    }
    assertEquals(listOf(listOf(10), emptyList()), listOf(10, 11).map { dueOn(EventType.Exam, it) })
    // A deadline stays until it's done, overdue from the day after its last one.
    assertEquals(listOf(listOf(9), listOf(10)), listOf(9, 12).map { dueOn(EventType.Deadline, it) })
    assertEquals(listOf(listOf(9), emptyList()), listOf(9, 12).map { dueOn(EventType.Deadline, it, done = true) })
  }
}
