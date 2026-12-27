package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.CalendarMatching
import io.github.dl4p1n.waypoint.calendar.EventMatches
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.find.FindStore
import io.github.dl4p1n.waypoint.find.findEvents
import io.github.dl4p1n.waypoint.home.HomeGlance
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.look.Look
import io.github.dl4p1n.waypoint.notify.CalendarPhoneReminders
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * The iPhone's To do with the calendars' events in it, and Home, the widget, Find and the notifications beside it: each
 * event is on each of them once, or on none. All made up; Dec 8 2026 is a Tuesday, and the phone is in Chicago.
 */
class TodoCalendarTest {
  private var now = LocalDateTime(2026, 12, 8, 9, 0, 0)
  private val zone = TimeZone.of("America/Chicago")

  private class Phone(val db: WaypointDatabase, val todo: TodoStore, val calendar: TodoCalendar, val matches: EventMatches, val model: TodoModel) {
    var school = 0L
  }

  private fun event(calendar: Long, uid: String, title: String, date: String, start: String? = null, end: String? = null, type: String = "Deadline", endDate: String? = null, group: String? = null) =
    OccurrenceEntity(
      calendarId = calendar, eventUid = uid, occurrence = date, title = title, group = group, allDay = start == null, startAt = start, endAt = end, date = date, endDate = endDate,
      type = type, guess = type, confidence = 90, typeSource = "guess",
    )

  private suspend fun Phone.fill() {
    school = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "calendar.example.com", addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(
      listOf(
        event(school, "quiz", "Made-up quiz", "2026-12-04"),
        // Until Thursday: its end is the day after.
        event(school, "fair", "Made-up fair", "2026-12-07", type = "Event", endDate = "2026-12-11"),
        event(school, "hours", "Office hours", "2026-12-08", "2026-12-08T20:00:00Z", "2026-12-08T21:00:00Z", "Appointment", group = "CS 220 - Made-up term"),
        event(school, "lecture", "Lecture", "2026-12-08", "2026-12-08T16:00:00Z", "2026-12-08T17:00:00Z", "Class"),
        event(school, "exam", "Chemistry exam", "2026-12-14", "2026-12-14T19:00:00Z", "2026-12-14T20:00:00Z", "Exam"),
        event(school, "paper", "Paper 2", "2026-12-08"),
        event(school, "party", "Far party", "2026-12-20", type = "Event"),
      )
    )
    todo.add(ItemEntity(kind = "Deadline", title = "Paper 2", dueDate = "2026-12-08"))
    todo.add(ItemEntity(kind = "Task", title = "Made-up laundry", dueDate = "2026-12-08"))
    matches.matchTypedItems()
  }

  private fun rows(state: TodoState) = state.groups.map { group -> group.label to group.rows.map { it.title } }

  private suspend fun Phone.settled(ready: (TodoState) -> Boolean) = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

  /** The match and the events are read on their own, so for a moment one can be there without the other. */
  private val TodoState.paired get() = matched.isNotEmpty() && groups.size == 3 && groups.sumOf { group -> group.rows.count { it.title == "Paper 2" } } == 1

  private fun TodoState.row(title: String) = groups.flatMap { it.rows }.single { it.title == title }

  @Test
  fun events_are_rows_under_their_days_as_on_the_pc_and_android() = withPhone {
    fill()
    val state = settled { it.paired }
    assertEquals(
      listOf("Overdue" to listOf("Made-up quiz"), "Today" to listOf("Office hours", "Made-up fair", "Paper 2", "Made-up laundry"), "Monday" to listOf("Chemistry exam")),
      rows(state),
    )
    val hours = state.row("Office hours")
    assertEquals("Appointment  ·  until 3:00 PM", TodoRows.underTitle(hours, state.events[hours.id]))
    assertEquals("Appointment  ·  until 3:00 PM  ·  CS 220", TodoRows.underTitle(hours, state.events[hours.id], withCourse = true))
    assertEquals(setOf(state.row("Paper 2").id), state.matched, "The typed one shows, with Not the same in its menu")

    // The day turns: the appointment is over, the fair goes on.
    now = LocalDateTime(2026, 12, 9, 8, 0, 0)
    model.checkDay()
    val next = settled { it.today == LocalDate(2026, 12, 9) && it.groups.none { group -> group.rows.any { row -> row.title == "Office hours" } } }
    assertEquals(listOf("Made-up fair"), next.groups.single { it.label == "Today" }.rows.map { it.title })
  }

  @Test
  fun the_box_and_the_menu_work_on_the_event() = withPhone {
    fill()
    val hours = settled { it.groups.size == 3 }.row("Office hours")
    model.toggle(hours)
    val done = settled { it.bar != null && it.row("Office hours").done }
    assertEquals(TodoWords.markedDone("Office hours"), done.bar?.text)
    model.undo()
    settled { it.bar == null && !it.row("Office hours").done }

    // It isn't an item, so what only a typed one has does nothing.
    model.rename(hours, "Something else")
    model.delete(hours)
    model.openEdit(hours.id)
    assertNull(model.edit.value)

    model.correct(hours, EventType.Class)
    val typed = settled { state -> state.bar != null && state.groups.none { group -> group.rows.any { it.title == "Office hours" } } }
    assertEquals(CalendarCorrections.typed("Office hours", EventType.Class), typed.bar?.text)
    model.undo()
    settled { state -> state.groups.any { group -> group.rows.any { it.title == "Office hours" } } }

    model.remindBefore(hours, 60)
    assertEquals(CalendarCorrections.reminding("Office hours", 60), settled { it.bar != null }.bar?.text)
    assertEquals(60, model.seriesRemindBefore(hours))
    model.closeBar()

    model.notTheSame(settled { it.matched.isNotEmpty() }.row("Paper 2"))
    val split = settled { it.bar != null && it.matched.isEmpty() && it.groups.sumOf { group -> group.rows.count { row -> row.title == "Paper 2" } } == 2 }
    assertEquals(CalendarCorrections.notTheSame("Paper 2"), split.bar?.text)
  }

  @Test
  fun a_correction_offers_the_ones_like_it() = withPhone {
    fill()
    db.calendars().insertOccurrences(listOf(event(school, "hours-2", "Office hours", "2026-12-09", "2026-12-09T20:00:00Z", "2026-12-09T21:00:00Z", "Appointment")))
    val row = settled { state -> state.groups.any { it.label == "Tomorrow" } }.groups.first { it.label == "Today" }.rows.first { it.title == "Office hours" }
    model.correct(row, null)
    assertEquals(CalendarCorrections.alsoFor(1), settled { it.bar != null }.bar?.also?.label)
    model.runAlso()
    val after = settled { it.bar?.text == CalendarCorrections.moreHid(1) }
    assertNull(after.bar?.also)
    settled { state -> state.groups.none { group -> group.rows.any { it.title == "Office hours" } } }
  }

  @Test
  fun home_the_widget_find_and_the_reminders_have_each_event_once_as_to_do_does() = withPhone {
    fill()
    val state = settled { it.paired }
    val items = state.groups.flatMap { it.rows }
    val today = LocalDate(2026, 12, 8)
    assertEquals(4, HomeGlance.leftToday(items, today))
    assertEquals(1, HomeGlance.overdue(items, today))
    assertEquals(listOf("Made-up quiz", "Office hours", "Made-up fair"), HomeGlance.upNext(items, today).map { it.title }, "To do's first three")
    assertEquals("Office hours", HomeGlance.nextTimed(items, now)?.title)

    val widget = WidgetSnapshot.of(todo.observe().first(), today, Look(), calendar.rowsNow(today))
    assertEquals(items.map { it.title }, widget.rows.map { it.title } + List(widget.more) { "Chemistry exam" })

    val find = FindStore(db, ListsStore(db) { now }, events = { findEvents(db, now.date, zone) })
    assertEquals(listOf("Office hours" to "To do, Dec 8"), find.look("office").found.map { it.title to it.where })
    assertEquals(1, find.look("paper").found.size)
    assertEquals(listOf("Lecture" to "Week, Dec 8, 10:00 AM"), find.look("lecture").found.map { it.title to it.where }, "A class is never on To do, so it's found on Week")
    assertEquals(listOf("To do, Dec 14", "Week, Dec 20"), find.look("exam").found.map { it.where } + find.look("far party").found.map { it.where })

    // Paper 2's reminders are the typed item's.
    val reminded = CalendarPhoneReminders(db, SharedFiles.rules, zone = { zone }).reminders(now).map { it.title }.toSet()
    assertEquals(false, reminded.any { "Paper 2" in it })
    assertEquals(true, reminded.any { "Chemistry exam" in it })
  }

  private fun withPhone(block: suspend Phone.() -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val matches = EventMatches(db, CalendarMatching(SharedFiles.guesser), { now }, { zone })
        val calendar = TodoCalendar(WeekStore(db, SharedFiles.rules, { now }, { zone }), SeriesCorrections(db, SharedFiles.rules, { now }), matches, { zone })
        val model = TodoModel(store, DoseStore(db, { now }, store), CoroutineScope(coroutineContext + job), calendar) { now.date }
        try {
          assertNotNull(Phone(db, store, calendar, matches, model)).block()
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
