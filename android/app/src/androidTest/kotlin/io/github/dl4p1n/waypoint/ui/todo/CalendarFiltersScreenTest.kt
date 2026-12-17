package io.github.dl4p1n.waypoint.ui.todo

import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.of
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinTimeZone
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.core.REMOVE_FILTER
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * To do's filter column with a made-up school calendar whose Canvas-style "[MADE 101]" events make a course group,
 * shown one step in after the calendar (docs/design/general-calendar-plan.md 2.4).
 */
@RunWith(AndroidJUnit4::class)
class CalendarFiltersScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var filters: FilterRepository
  private var calendarId = 0L

  private class MemoryPrefs : ListPrefs {
    override var hideDone = false
    override var filterId: Long? = null
    override var setupCard: String? = SetupCard.DONE
  }

  private val prefs = MemoryPrefs()

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val now = Now { today.atTime(10, 0) }
    repo = TodoRepository(db, now)
    filters = FilterRepository(db, now)
    runBlocking {
      calendarId = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "calendar.example.com", addedAt = "2026-11-01T09:00:00"))
      db.calendars().insert(today.plusDays(1), "made-paper", "Paper 2", "MADE 101 - Fall 2026")
      db.calendars().insert(today.plusDays(2), "made-reading", "Reading response", "MADE 101")
      // A past event's group doesn't make a filter.
      db.calendars().insert(today.minusDays(5), "made-old", "Old quiz", "MADE 999")
      repo.add(Item(0, ItemKind.Task, "Made-up errand", today))
    }
  }

  private suspend fun io.github.dl4p1n.waypoint.data.calendar.CalendarDao.insert(date: LocalDate, uid: String, title: String, group: String): Long {
    val row =
      OccurrenceEntity(
        calendarId = calendarId, eventUid = uid, occurrence = "", title = title, group = group, allDay = true, date = date.toString(),
        type = EventType.Deadline.name, guess = EventType.Deadline.name, typeSource = "guess",
      )
    insertOccurrences(listOf(row))
    return occurrencesOf(calendarId).first { it.eventUid == uid }.id
  }

  private fun show(): TodoViewModel {
    val rows = runBlocking { db.calendars().occurrencesOf(calendarId) }.map { it.toStored() }
    val calendarRows = flowOf(CalendarTodo.rows(rows.filter { !it.date.toJavaLocalDate().isBefore(today) }, today, ZoneId.systemDefault()))
    val viewModel = TodoViewModel(repo, prefs, MessageBus(), filters, calendarRows = calendarRows)
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}) } }
    return viewModel
  }

  /** Waits until Personal is made and the column shows the calendar's group. */
  private fun ready() =
    compose.waitUntil(5_000) {
      compose.onAllNodes(androidx.compose.ui.test.hasText("Personal  ·  1")).fetchSemanticsNodes().isNotEmpty() &&
        compose.onAllNodes(androidx.compose.ui.test.hasText("MADE 101  ·  2")).fetchSemanticsNodes().isNotEmpty()
    }

  private fun tag(name: String): String {
    val filter = runBlocking { filters.observe().first() }.first { it.name == name }
    return TodoTags.filter(filter.id.toString())
  }

  @Test
  fun the_calendar_comes_first_with_its_group_one_step_in() {
    show()
    ready()

    compose.onNodeWithText("Made-up school  ·  2").assertExists()
    compose.onNodeWithText("MADE 101  ·  2").assertExists()
    compose.onNodeWithText("Personal  ·  1").assertExists()
    compose.onNodeWithText("MADE 999", substring = true).assertDoesNotExist()

    val calendar = compose.onNodeWithTag(tag("Made-up school")).fetchSemanticsNode().boundsInRoot
    val group = compose.onNodeWithTag(tag("MADE 101")).fetchSemanticsNode().boundsInRoot
    val personal = compose.onNodeWithTag(tag("Personal")).fetchSemanticsNode().boundsInRoot
    val step = with(compose.density) { NESTED_INDENT.toPx() }
    // The group sits after its calendar, a step further from it than Personal sits from the group.
    assertTrue(group.left - calendar.right >= step - 1)
    assertTrue(group.left - calendar.right > personal.left - group.right)
    assertEquals(calendar.center.y, group.center.y, with(compose.density) { 2.dp.toPx() })
  }

  @Test
  fun picking_the_calendar_or_its_group_shows_its_events_and_personal_shows_typed_items() {
    show()
    ready()

    compose.onNodeWithTag(tag("MADE 101")).performClick().assertIsSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("MADE 101")
    compose.onNodeWithText("Paper 2").assertExists()
    compose.onNodeWithText("Made-up errand").assertDoesNotExist()
    assertEquals(TodoFilters.groupFilterId("MADE 101"), prefs.filterId)

    compose.onNodeWithTag(tag("Made-up school")).performClick()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Made-up school")
    compose.onNodeWithText("Reading response").assertExists()

    compose.onNodeWithTag(tag("Personal")).performClick()
    compose.onNodeWithText("Made-up errand").assertExists()
    compose.onNodeWithText("Paper 2").assertDoesNotExist()
  }

  @Test
  fun a_filter_picked_on_week_is_open_when_to_do_shows_again() {
    val viewModel = show()
    ready()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")

    prefs.filterId = TodoFilters.calendarFilterId(calendarId)
    compose.runOnIdle { viewModel.takeUpRememberedFilter() }
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Made-up school")
    compose.onNodeWithTag(tag("Made-up school")).assertIsSelected()
  }

  @Test
  fun a_calendar_has_no_filter_menu() {
    show()
    ready()

    compose.onNodeWithTag(tag("Made-up school")).performTouchInput { longClick() }
    compose.onNodeWithText(TodoFilters.REMOVE_FILTER).assertDoesNotExist()
  }

  @Test
  fun week_with_the_calendar_picked_shows_only_its_events() {
    val zone = ZoneId.systemDefault()
    val sunday = io.github.dl4p1n.waypoint.week.WeekLayout.startOf(today.toKotlinLocalDate())
    val now = today.atTime(8, 0)
    val list = runBlocking { filters.ensurePersonal(); filters.observe().first() }
    val school = list.first { it.name == "Made-up school" }
    val occurrences = runBlocking { db.calendars().occurrencesOf(calendarId) }.map { it.toStored() }
    val items = listOf(Item(9, ItemKind.Reminder, "Made-up call", today.plusDays(1), java.time.LocalTime.of(16, 30)))
    val commitments = io.github.dl4p1n.waypoint.calendar.Commitments(emptyList(), emptyList(), zone.toKotlinTimeZone(), io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles.rules(compose.activity.assets))
    var picked: io.github.dl4p1n.waypoint.filters.TodoFilter? = school
    compose.setContent {
      WaypointTheme {
        io.github.dl4p1n.waypoint.ui.week.WeekContent(
          io.github.dl4p1n.waypoint.week.WeekSources.build(sunday, items.map { ItemEntity.of(it) }, commitments, occurrences, now.toKotlinLocalDateTime(), zone.toKotlinTimeZone(), filter = school, filters = list),
          now,
          onPickFilter = { picked = it },
        )
      }
    }
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.week.WeekTags.filter(school)).assertIsSelected()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.week.WeekTags.strip("Paper 2")).assertExists()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.week.WeekTags.block("Made-up call")).assertDoesNotExist()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.week.WeekTags.filter(null)).performClick()
    assertEquals(null, picked)
  }
}
