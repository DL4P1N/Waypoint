package io.github.dl4p1n.waypoint.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HiddenSeries
import io.github.dl4p1n.waypoint.core.calendar.UnsureSeries
import io.github.dl4p1n.waypoint.data.calendar.AlsoAction
import io.github.dl4p1n.waypoint.data.calendar.CalendarRow
import io.github.dl4p1n.waypoint.data.calendar.ScheduleReply
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Schedule: a calendar's own options, Check these and Hidden, with the contract's words. Made-up data. */
@RunWith(AndroidJUnit4::class)
class CalendarOptionsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val family = CalendarInfo(1, "c1", "Made-up family", "calendar.example.com", travelMinutes = 10)
  private val volunteer = UnsureSeries(1, "volunteer", "Volunteer shift", "Made-up family", EventType.Shift)
  private val trash = HiddenSeries(7, 1, "Trash pickup", "Made-up family")

  private val saved = mutableListOf<CalendarOptionsDraft>()
  private val picked = mutableListOf<Pair<String, EventType?>>()
  private val shown = mutableListOf<Long>()

  private fun show(unsure: List<UnsureSeries> = listOf(volunteer), hidden: List<HiddenSeries> = listOf(trash)) {
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          ScheduleSectionContent(
            entries = emptyList(),
            calendars = listOf(CalendarRow(family, "Read at 10:00 AM. 6 events.")),
            reading = true,
            onAddEntry = {},
            onEditEntry = {},
            onDeleteEntry = { ScheduleReply("") },
            onReading = {},
            onAddLink = { ScheduleReply("") },
            onRefresh = {},
            onDeleteCalendar = { ScheduleReply("") },
            unsure = unsure,
            onCheck = { series, type ->
              picked += series.eventUid to type
              ScheduleReply(CalendarCorrections.typed(series.title, type!!), undo = {}, also = AlsoAction(CalendarCorrections.alsoFor(2)) { ScheduleReply(CalendarCorrections.moreTyped(2, type)) })
            },
            hidden = hidden,
            onShowAgain = {
              shown += it.ruleId
              ScheduleReply(CalendarCorrections.showsAgain(it.title))
            },
            onSaveOptions = { _, draft ->
              saved += draft
              val minutes = CalendarCorrections.travel(draft.travel)
              ScheduleReply(if (minutes == null) CalendarCorrections.TRAVEL_PROBLEM else CalendarCorrections.saved(family.name), ok = minutes != null)
            },
          )
        }
      }
    }
  }

  @Test
  fun a_calendars_options_open_under_it_and_save() {
    show()
    compose.onNodeWithTag(ScheduleTags.options(1)).performScrollTo().performClick()
    compose.onNodeWithText(CalendarCorrections.OPTIONS_NOTE).assertExists()
    compose.onNodeWithTag(CalendarOptionTags.usually(1, null)).assertExists()
    compose.onNodeWithTag(CalendarOptionTags.usually(1, EventType.Exam)).performScrollTo().performClick()
    compose.onNodeWithTag(CalendarOptionTags.travel(1)).performScrollTo().performTextReplacement("25")
    compose.onNodeWithTag(CalendarOptionTags.reminders(1)).performScrollTo().performClick()
    compose.onNodeWithTag(CalendarOptionTags.leave(1)).performScrollTo().performClick()
    compose.onNodeWithTag(CalendarOptionTags.save(1)).performScrollTo().performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Saved. Made-up family uses these straight away.")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(CalendarOptionsDraft(EventType.Exam, "25", reminders = false, leaveAlerts = true), saved.single())

    compose.onNodeWithTag(CalendarOptionTags.travel(1)).performScrollTo().performTextReplacement("300")
    compose.onNodeWithTag(CalendarOptionTags.save(1)).performScrollTo().performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText(CalendarCorrections.TRAVEL_PROBLEM)).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun check_these_carries_its_count_and_a_pick_says_so_with_also_for_like_it() {
    show()
    compose.onNodeWithText("Check these · 1").performScrollTo().assertExists()
    compose.onNodeWithText(CalendarCorrections.CHECK_NOTE).assertExists()
    compose.onNodeWithText("Volunteer shift · Made-up family · maybe Work shift").assertExists()
    compose.onNodeWithTag(CalendarOptionTags.checkType(1, "volunteer", EventType.Event)).performScrollTo().performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Every 'Volunteer shift' is an event now.")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(listOf("volunteer" to EventType.Event), picked)
    compose.onNodeWithTag(UndoBarTags.SECOND).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("2 more like it are events now.")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun hidden_lists_each_series_with_show_again() {
    show()
    compose.onNodeWithText(CalendarCorrections.HIDDEN_TITLE).performScrollTo().assertExists()
    compose.onNodeWithText("Trash pickup · Made-up family").assertExists()
    compose.onNodeWithTag(CalendarOptionTags.showAgain(7)).performScrollTo().performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Trash pickup shows again.")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(listOf(7L), shown)
  }

  @Test
  fun neither_list_shows_when_empty() {
    show(unsure = emptyList(), hidden = emptyList())
    compose.onNodeWithTag(CalendarOptionTags.CHECK_THESE).assertDoesNotExist()
    compose.onNodeWithTag(CalendarOptionTags.HIDDEN).assertDoesNotExist()
  }
}
