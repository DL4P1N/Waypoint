package io.github.dl4p1n.waypoint.ui.todo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarHttp
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.MemoryLinkStore
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Calendar rows on To do (plan 2.5 and 3.4): What is this? sticks across a read, Also for N like it, Hide this
 * series, and Not the same on a typed item that stands in for a calendar event. A real database and a fake web; all
 * events are all-day and made up, so the phone's zone doesn't matter. Wednesday Dec 9 2026.
 */
@RunWith(AndroidJUnit4::class)
class CalendarRowsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 12, 9)
  private val zone = ZoneId.systemDefault()
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var schedule: ScheduleRepository

  private class MemoryPrefs : ListPrefs {
    override var hideDone = false
    override var filterId: Long? = null
    override var setupCard: String? = SetupCard.DONE
  }

  private fun allDay(uid: String, title: String, date: String, next: String) =
    listOf("BEGIN:VEVENT", "UID:$uid", "DTSTART;VALUE=DATE:$date", "DTEND;VALUE=DATE:$next", "SUMMARY:$title", "END:VEVENT")

  private val body =
    (listOf("BEGIN:VCALENDAR", "VERSION:2.0", "X-WR-CALNAME:Made-up family") +
        allDay("q1", "Quiz 1 [MADE 101]", "20261210", "20261211") +
        allDay("q2", "Quiz 2 [MADE 101]", "20261210", "20261211") +
        allDay("trash", "Trash pickup", "20261210", "20261211") +
        allDay("paper", "Paper 2 [MADE 101]", "20261211", "20261212") +
        listOf("END:VCALENDAR"))
      .joinToString("\r\n", postfix = "\r\n")

  @Before
  fun open() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = WaypointDatabase.inMemory(context)
    repo = TodoRepository(db, Now { today.atTime(10, 0) })
    schedule =
      ScheduleRepository(
        db,
        MemoryLinkStore(readLinks = false),
        CalendarFetcher(CalendarHttp { _, _, _ -> HttpAnswer(200, emptyMap(), body.toByteArray()) }) { today.atTime(10, 0).atZone(zone).toInstant() },
        rules = { SharedCalendarFiles.rules(context.assets) },
        zones = { SharedCalendarFiles.windowsZones(context.assets) },
        clock = { today.atTime(10, 0).atZone(zone).toInstant() },
        zone = { zone },
      )
  }

  private fun show() {
    val viewModel =
      TodoViewModel(
        repo,
        MemoryPrefs(),
        MessageBus(),
        calendarRows = schedule.observeOccurrences(today.minusDays(30), today.plusDays(15)).map { CalendarTodo.rows(it, today, zone) },
        calendarDone = { id, done -> schedule.setDone(id, done) },
        calendar =
          CalendarHooks(
            schedule.observeMatchedItems(),
            { id, type -> schedule.correct(id, type) },
            { id, title -> schedule.notTheSame(id, title) },
            remindBefore = { id, minutes -> schedule.remindBefore(id, minutes) },
            seriesRemindBefore = { id -> schedule.seriesRemindBefore(id) },
          ),
      )
    compose.setContent {
      WaypointTheme {
        TodoRoute(viewModel, onOpen = {}, menu = { item -> if (CalendarTodo.isCalendarRow(item)) CalendarRowMenu(item, viewModel) else ItemMenu(item, viewModel) })
      }
    }
  }

  private fun rowId(uid: String) = runBlocking { -db.calendars().occurrencesOf(db.calendars().active().single().id).single { it.eventUid == uid }.id }

  private fun typeOf(uid: String) = runBlocking { db.calendars().occurrencesOf(db.calendars().active().single().id).single { it.eventUid == uid }.type.let(EventType::valueOf) }

  private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

  private fun waitFor(text: String) = compose.waitUntil(5_000) { count(text) > 0 }

  @Test
  fun what_is_this_sticks_across_a_read_and_also_for_like_it_takes_the_rest() {
    runBlocking { schedule.addLink("https://calendar.example.com/made-up.ics") }
    show()
    waitFor("Quiz 1")

    compose.onNodeWithTag(TodoTags.menu(rowId("q1"))).performClick()
    compose.onNodeWithTag(TodoTags.WHAT_IS_THIS).performClick()
    compose.onNodeWithTag(TodoTags.type(EventType.Exam)).performClick()
    waitFor("Every 'Quiz 1' is an exam now.")
    compose.onNodeWithText("Undo").assertExists()
    compose.onNodeWithTag(UndoBarTags.SECOND).assertExists()
    compose.onNodeWithText("Also for 1 like it").performClick()
    waitFor("1 more like it is an exam now.")
    assertEquals(EventType.Exam, typeOf("q2"))

    // The next read keeps both.
    runBlocking { schedule.readAgain(db.calendars().active().single().id) }
    assertEquals(EventType.Exam, typeOf("q1"))
    assertEquals(EventType.Exam, typeOf("q2"))
    compose.onNodeWithText("Quiz 1").assertExists()
  }

  @Test
  fun hide_this_series_takes_the_row_away_for_good() {
    runBlocking { schedule.addLink("https://calendar.example.com/made-up.ics") }
    show()
    waitFor("Trash pickup")

    compose.onNodeWithTag(TodoTags.menu(rowId("trash"))).performClick()
    compose.onNodeWithTag(TodoTags.WHAT_IS_THIS).performClick()
    compose.onNodeWithTag(TodoTags.HIDE_SERIES).performClick()
    waitFor("Hid every 'Trash pickup'.")
    compose.waitUntil(5_000) { count("Trash pickup") == 0 }
    runBlocking { schedule.readAgain(db.calendars().active().single().id) }
    compose.waitForIdle()
    assertEquals(0, count("Trash pickup"))

    compose.onNodeWithText("Undo").performClick()
    waitFor("Trash pickup")
  }

  @Test
  fun a_typed_item_shows_once_until_not_the_same() {
    val typed = runBlocking { repo.add(Item(0, ItemKind.Deadline, "Paper 2", today.plusDays(2))) }
    runBlocking { schedule.addLink("https://calendar.example.com/made-up.ics") }
    show()
    waitFor("Paper 2")
    compose.waitForIdle()
    assertEquals(1, count("Paper 2"))

    compose.onNodeWithTag(TodoTags.menu(typed.id)).performClick()
    compose.onNodeWithTag(TodoTags.NOT_THE_SAME).performClick()
    waitFor("Paper 2 and the calendar event show on their own now.")
    compose.waitUntil(5_000) { count("Paper 2") == 2 }
    assertTrue(runBlocking { schedule.observeMatchedItems().first() }.isEmpty())
  }

  @Test
  fun a_calendar_appointment_row_says_appointment() {
    runBlocking { schedule.addLink("https://calendar.example.com/made-up.ics") }
    runBlocking { schedule.correct(-rowId("trash"), EventType.Appointment) }
    show()
    waitFor("Trash pickup")
    compose.onNodeWithText("Appointment").assertExists()
  }

  @Test
  fun remind_me_before_saves_for_the_series_with_undo_and_offers_no_reminder_after() {
    runBlocking { schedule.addLink("https://calendar.example.com/made-up.ics") }
    show()
    waitFor("Trash pickup")

    compose.onNodeWithTag(TodoTags.menu(rowId("trash"))).performClick()
    compose.onNodeWithTag(TodoTags.REMIND_BEFORE).performClick()
    compose.onNodeWithText("15 minutes").assertExists()
    compose.onNodeWithText("The evening before").assertExists()
    compose.onNodeWithTag(TodoTags.NO_REMINDER).assertDoesNotExist()
    compose.onNodeWithTag(TodoTags.remind(60)).performClick()
    waitFor("Waypoint reminds you 1 hour before every 'Trash pickup'.")
    compose.onNodeWithText("Undo").assertExists()
    assertEquals(60, runBlocking { schedule.seriesRemindBefore(-rowId("trash")) })

    compose.onNodeWithTag(TodoTags.menu(rowId("trash"))).performClick()
    compose.onNodeWithTag(TodoTags.REMIND_BEFORE).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag(TodoTags.NO_REMINDER)).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag(TodoTags.NO_REMINDER).performClick()
    waitFor("No reminders for every 'Trash pickup' now.")
    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { runBlocking { schedule.seriesRemindBefore(-rowId("trash")) } == 60 }
  }
}
