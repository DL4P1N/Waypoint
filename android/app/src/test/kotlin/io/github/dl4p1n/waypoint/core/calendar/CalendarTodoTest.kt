package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.week.WeekSources
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calendar events on To do (plan 2.6) and the Week page's gathering. Made-up data; Dec 9 2026 is a Wednesday. */
class CalendarTodoTest {
  private val zone = ZoneId.of("America/Chicago")
  private val today = LocalDate.of(2026, 12, 9)

  private fun stored(id: Long, title: String, type: EventType, date: LocalDate, start: LocalTime? = LocalTime.of(10, 0), repeats: Boolean = false, done: Boolean = false) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = start == null,
      start = start?.let { LocalDateTime.of(date, it).atZone(zone).toInstant() },
      end = start?.let { LocalDateTime.of(date, it).plusHours(1).atZone(zone).toInstant() },
      date = date, endDate = null, location = null, repeats = repeats, type = type, done = done,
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

  @Test
  fun the_week_gathers_schedule_calendar_and_typed_items() {
    val sunday = LocalDate.of(2026, 12, 6)
    val entry = ScheduleEntry("1", "CS 101", EventType.Class, setOf(java.time.DayOfWeek.MONDAY), LocalTime.of(9, 0), LocalTime.of(10, 15))
    val occurrences = listOf(stored(5, "Dentist", EventType.Appointment, today.plusDays(1)), stored(6, "Trip", EventType.Event, today.plusDays(2), start = null))
    val calendar = CalendarInfo(1, "c", "Family", "calendar.example.com")
    val commitments = Commitments(listOf(entry), occurrences.mapNotNull { it.toCommitment(zone, calendar) }, zone, SharedFiles.rules)
    val items =
      listOf(
        Item(1, ItemKind.Reminder, "Call the made-up office", today, LocalTime.of(16, 30)),
        Item(2, ItemKind.Task, "Made-up chore", today),
        Item(3, ItemKind.Task, "Someday"),
        Item(4, ItemKind.Task, "Next month", today.plusDays(30)),
      )
    val view = WeekSources.build(sunday, items, commitments, occurrences, LocalDateTime.of(today, LocalTime.NOON), zone)

    assertEquals("Dec 6 to 12", view.label)
    assertTrue(view.isThisWeek)
    assertEquals(1, view.undated)
    val blocks = view.plan.days.flatMap { day -> day.blocks.map { day.date to it.entry.title } }
    assertTrue(blocks.contains(sunday.plusDays(1) to "CS 101"))
    assertTrue(blocks.contains(today to "Call the made-up office"))
    assertTrue(blocks.contains(today.plusDays(1) to "Dentist"))
    val strip = view.plan.days.flatMap { day -> day.strip.map { day.date to it.title } }
    assertEquals(listOf(today to "Made-up chore", today.plusDays(2) to "Trip"), strip)
    assertEquals("1 item with no date is in the list.", WeekSources.undatedLine(1))
    assertEquals("4 items with no date are in the list.", WeekSources.undatedLine(4))
  }

  @Test
  fun on_week_a_typed_item_standing_in_for_an_event_follows_its_calendar_filter_not_personal() {
    val sunday = LocalDate.of(2026, 12, 6)
    val school = io.github.dl4p1n.waypoint.core.TodoFilters.calendarFilters(listOf(io.github.dl4p1n.waypoint.core.FilterCalendar(1, "Made-up school", 0)), emptyList())
    val personal = io.github.dl4p1n.waypoint.core.TodoFilter(9, "Personal", io.github.dl4p1n.waypoint.core.FilterSource.Personal)
    val filters = school + personal
    val paper = Item(1, ItemKind.Task, "Made-up paper", today)
    val occurrences = listOf(stored(5, "Made-up paper", EventType.Deadline, today, start = null).copy(matchedItemId = 1))
    val commitments = Commitments(emptyList(), emptyList(), zone, SharedFiles.rules)
    fun strip(filter: io.github.dl4p1n.waypoint.core.TodoFilter) =
      WeekSources.build(sunday, listOf(paper), commitments, occurrences, LocalDateTime.of(today, LocalTime.NOON), zone, filter = filter, filters = filters)
        .plan.days.flatMap { day -> day.strip.map { it.title } }
    assertEquals(listOf("Made-up paper"), strip(school.first()))
    assertEquals(emptyList<String>(), strip(personal))
  }
}
