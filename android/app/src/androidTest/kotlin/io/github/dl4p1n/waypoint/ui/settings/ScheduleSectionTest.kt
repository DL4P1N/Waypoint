package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.ui.test.assertIsNotEnabled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.toKotlinDayOfWeek
import kotlinx.datetime.toKotlinLocalTime
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.CalendarLinks
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.ScheduleForm
import io.github.dl4p1n.waypoint.data.calendar.CalendarRow
import io.github.dl4p1n.waypoint.data.calendar.ScheduleReply
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.DayOfWeek
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Schedule: the opt-in for calendar links, adding a link, the regular schedule's rows and its form. */
@RunWith(AndroidJUnit4::class)
class ScheduleSectionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val lecture = ScheduleEntry(
      "3",
      "CS 101",
      EventType.Class,
      setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY).map { it.toKotlinDayOfWeek() }.toSet(),
      LocalTime.of(9, 0).toKotlinLocalTime(),
      LocalTime.of(10, 15).toKotlinLocalTime(),
      place = "ABC 100",
      travelMinutes = 20,
    )

  @Test
  fun calendar_links_ask_first_then_take_a_link() {
    val added = mutableListOf<String>()
    compose.setContent {
      var reading by remember { mutableStateOf(false) }
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          ScheduleSectionContent(
            entries = emptyList(),
            calendars = if (added.isEmpty()) emptyList() else listOf(CalendarRow(CalendarInfo(1, "c", "Made-up family", "calendar.example.com"), "Read at 10:00 AM. 3 events.")),
            reading = reading,
            onAddEntry = {},
            onEditEntry = {},
            onDeleteEntry = { ScheduleReply("") },
            onReading = { reading = it },
            onAddLink = { link ->
              added += link
              ScheduleReply("Added Made-up family with 3 events. Waypoint reads it again every hour.")
            },
            onRefresh = {},
            onDeleteCalendar = { ScheduleReply("") },
          )
        }
      }
    }
    compose.onNodeWithText(ScheduleForm.EMPTY).assertExists()
    compose.onNodeWithText(CalendarLinks.READ_NOTE).assertExists()
    compose.onNodeWithTag(ScheduleTags.LINK_FIELD).assertDoesNotExist()

    compose.onNodeWithTag(ScheduleTags.READ_SWITCH).performScrollTo().performClick()
    compose.onNodeWithTag(ScheduleTags.READ_SWITCH).assertIsOn()
    compose.onNodeWithTag(ScheduleTags.LINK_FIELD).performScrollTo().performTextInput("webcal://calendar.example.com/made-up.ics")
    compose.onNodeWithTag(ScheduleTags.ADD_LINK).performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals(listOf("webcal://calendar.example.com/made-up.ics"), added)
    compose.onNodeWithText("Added Made-up family with 3 events. Waypoint reads it again every hour.").assertExists()
  }

  @Test
  fun a_regular_entry_shows_with_edit_and_delete_and_undo() {
    var undone = false
    var edited: Long? = null
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          ScheduleSectionContent(
            entries = listOf(3L to lecture),
            calendars = emptyList(),
            reading = false,
            onAddEntry = {},
            onEditEntry = { edited = it },
            onDeleteEntry = { ScheduleReply("Deleted CS 101", undo = { undone = true }) },
            onReading = {},
            onAddLink = { ScheduleReply("") },
            onRefresh = {},
            onDeleteCalendar = { ScheduleReply("") },
          )
        }
      }
    }
    compose.onNodeWithText("CS 101  Mon, Wed  9:00 AM to 10:15 AM  ABC 100").assertExists()
    compose.onNodeWithText("Class  ·  leave 20 minutes early").assertExists()
    compose.onNodeWithText("Edit").performClick()
    assertEquals(3L, edited)
    compose.onNodeWithText("Delete").performClick()
    compose.onNodeWithText("Deleted CS 101").assertExists()
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertEquals(true, undone)
  }

  @Test
  fun the_form_says_what_is_missing_and_saves_a_draft() {
    val saved = mutableListOf<ScheduleDraft>()
    var done: String? = null
    compose.setContent {
      WaypointTheme {
        ScheduleEntryForm(
          initial = null,
          onSave = { draft ->
            saved += draft
            if (draft.days.isEmpty()) ScheduleReply("Pick the days ${draft.name} happens.", ok = false) else ScheduleReply("Saved. Waypoint uses it straight away.")
          },
          onDone = { done = it },
          onClose = {},
        )
      }
    }
    // The name field opens the keyboard, and imePadding then animates the form on the real clock, which the test
    // clock doesn't wait for. Clicks by position can land on the old layout in a busy run, so these use the
    // semantics click, and the results are waited for rather than read straight away.
    compose.onNodeWithTag(ScheduleFormTags.NAME).performTextInput("Soccer practice")
    compose.onNodeWithTag(ScheduleFormTags.type(EventType.Event)).performSemanticsAction(SemanticsActions.OnClick)
    compose.onNodeWithTag(ScheduleFormTags.SAVE).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitUntil(10_000) { compose.onAllNodesWithTag(ScheduleFormTags.PROBLEM).fetchSemanticsNodes().isNotEmpty() }
    assertNull(done)

    compose.onNodeWithTag(ScheduleFormTags.day(DayOfWeek.TUESDAY)).performSemanticsAction(SemanticsActions.OnClick)
    compose.onNodeWithTag(ScheduleFormTags.SAVE).performSemanticsAction(SemanticsActions.OnClick)
    compose.waitUntil(10_000) { done != null }
    assertEquals("Saved. Waypoint uses it straight away.", done)
    assertEquals(EventType.Event, saved.last().type)
    assertEquals(setOf(DayOfWeek.TUESDAY), saved.last().days)
  }

  @Test
  fun save_tapped_twice_saves_once_and_closes_once() {
    var saves = 0
    var closed = 0
    val written = CompletableDeferred<Unit>()
    compose.setContent {
      WaypointTheme {
        ScheduleEntryForm(
          initial = null,
          onSave = {
            saves++
            written.await()
            ScheduleReply("Saved. Waypoint uses it straight away.")
          },
          onDone = { closed++ },
          onClose = {},
        )
      }
    }
    // Both taps land on the same frame, before the first save is written.
    val tap = compose.onNodeWithTag(ScheduleFormTags.SAVE).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    compose.runOnUiThread {
      tap()
      tap()
    }
    compose.onNodeWithTag(ScheduleFormTags.SAVE).assertIsNotEnabled()
    written.complete(Unit)
    compose.waitUntil(10_000) { closed > 0 }
    compose.waitForIdle()
    assertEquals(1, saves)
    assertEquals(1, closed)
  }

  @Test
  fun a_work_shift_offers_no_time_to_leave() {
    compose.setContent { WaypointTheme { ScheduleEntryForm(initial = null, onSave = { ScheduleReply("") }, onDone = {}, onClose = {}) } }
    compose.onNodeWithTag(ScheduleFormTags.LEAVE).assertExists()
    compose.onNodeWithTag(ScheduleFormTags.type(EventType.Shift)).performClick()
    compose.onNodeWithTag(ScheduleFormTags.LEAVE).assertDoesNotExist()
    compose.onNodeWithText(ScheduleForm.WORK_NOTE).performScrollTo().assertExists()
  }
}
