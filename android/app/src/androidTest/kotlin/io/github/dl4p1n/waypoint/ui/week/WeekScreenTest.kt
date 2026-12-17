package io.github.dl4p1n.waypoint.ui.week

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.week.WeekSources
import io.github.dl4p1n.waypoint.ui.common.Figures
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.of
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toKotlinDayOfWeek
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinTimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Week page with a made-up weekly class, a calendar shift and an all-day event, in the week of Wednesday Dec 9
 * 2026. Free time is shaded and blocks open their menu when tapped.
 */
@RunWith(AndroidJUnit4::class)
class WeekScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val zone = ZoneId.systemDefault()
  private val sunday = LocalDate.of(2026, 12, 6)
  private val now = LocalDateTime.of(2026, 12, 9, 8, 0)
  private val rules: GuessRules by lazy { SharedCalendarFiles.rules(compose.activity.assets) }

  private fun stored(id: Long, title: String, type: EventType, date: LocalDate, start: LocalTime?, hours: Long = 1, endDate: LocalDate? = null) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = start == null,
      start = start?.let { LocalDateTime.of(date, it).atZone(zone).toInstant().toKotlinInstant() },
      end = start?.let { LocalDateTime.of(date, it).plusHours(hours).atZone(zone).toInstant().toKotlinInstant() },
      date = date.toKotlinLocalDate(), endDate = endDate?.toKotlinLocalDate(), location = null, repeats = false, type = type,
    )

  private fun kdays(vararg days: DayOfWeek) = days.map { it.toKotlinDayOfWeek() }.toSet()

  /** The shared WeekSources.build, from this test's java.time values and Item rows. */
  private fun build(start: LocalDate, items: List<Item>, commitments: Commitments, occurrences: List<StoredOccurrence>, now: LocalDateTime, zone: ZoneId) =
    WeekSources.build(start.toKotlinLocalDate(), items.map { ItemEntity.of(it) }, commitments, occurrences, now.toKotlinLocalDateTime(), zone.toKotlinTimeZone())

  private fun view(start: LocalDate = sunday) = run {
    val lecture = ScheduleEntry("4", "CS 101", EventType.Class, kdays(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), kotlinx.datetime.LocalTime(9, 0), kotlinx.datetime.LocalTime(10, 15), place = "ABC 100")
    val occurrences =
      listOf(
        stored(1, "Opening", EventType.Shift, sunday.plusDays(6), LocalTime.of(10, 0), 6),
        stored(2, "Made-up trip", EventType.Event, sunday.plusDays(5), null, endDate = sunday.plusDays(7)),
        stored(3, "Lunch with Sam", EventType.Event, sunday.plusDays(4), LocalTime.of(12, 0)),
      )
    val calendar = CalendarInfo(1, "c", "Family", "calendar.example.com", usually = EventType.Shift)
    val commitments = Commitments(listOf(lecture), occurrences.mapNotNull { it.toCommitment(calendar) }, zone.toKotlinTimeZone(), rules)
    val items = listOf(Item(9, ItemKind.Task, "Someday"), Item(10, ItemKind.Reminder, "Call the made-up office", now.toLocalDate(), LocalTime.of(16, 30)))
    build(start, items, commitments, occurrences, now, zone)
  }

  @Test
  fun the_class_shift_and_all_day_event_are_in_their_places() {
    var done: Pair<Long, Boolean>? = null
    var edited: Long? = null
    compose.setContent {
      WaypointTheme {
        WeekContent(view(), now, actions = WeekActions(setDone = { o, d -> done = o.id to d }, editEntry = { edited = it }))
      }
    }
    compose.onNodeWithTag(WeekTags.LABEL).assertTextEquals("Dec 6 to 12")
    compose.onNodeWithTag(WeekTags.THIS_WEEK).assertIsNotEnabled()
    compose.onNodeWithTag(WeekTags.UNDATED).assertTextEquals("1 item with no date is in the list.")
    compose.onNodeWithTag(WeekTags.day(LocalDate.of(2026, 12, 9))).assertTextEquals("Wed 9")

    // The all-day trip is in the strips of Friday and Saturday.
    assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(WeekTags.strip("Made-up trip"))).fetchSemanticsNodes().size)
    // CS 101 twice (Monday and Wednesday), the Saturday shift, and lunch.
    assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(WeekTags.block("CS 101"))).fetchSemanticsNodes().size)
    compose.onNodeWithTag(WeekTags.block("Opening")).performScrollTo().assertExists()
    // Thursday is free around lunch: 8 AM to 12 PM and 1 PM to 10 PM.
    assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(WeekTags.free(LocalDate.of(2026, 12, 10))), useUnmergedTree = true).fetchSemanticsNodes().size)

    // A regular entry's block offers Edit; a calendar event's offers Mark done.
    compose.onAllNodes(androidx.compose.ui.test.hasTestTag(WeekTags.block("CS 101")))[0].performScrollTo().performClick()
    compose.onNodeWithText("Edit").performClick()
    assertEquals(4L, edited)
    compose.onNodeWithTag(WeekTags.block("Lunch with Sam")).performScrollTo().performClick()
    compose.onNodeWithText("Mark done").performClick()
    assertEquals(3L to true, done)
  }

  @Test
  fun previous_this_and_next_week_move_the_page() {
    var moves = ""
    compose.setContent {
      WaypointTheme {
        WeekContent(view(sunday.plusWeeks(1)), now, onPrevious = { moves += "p" }, onThisWeek = { moves += "t" }, onNext = { moves += "n" })
      }
    }
    compose.onNodeWithTag(WeekTags.LABEL).assertTextEquals("Dec 13 to 19")
    compose.onNodeWithTag(WeekTags.THIS_WEEK).assertIsEnabled().performClick()
    compose.onNodeWithTag(WeekTags.PREVIOUS).performClick()
    compose.onNodeWithTag(WeekTags.NEXT).performClick()
    assertEquals("tpn", moves)
  }

  @Test
  fun the_next_figure_names_the_next_commitment() {
    val lecture = ScheduleEntry("4", "CS 101", EventType.Class, kdays(DayOfWeek.WEDNESDAY), kotlinx.datetime.LocalTime(9, 0), kotlinx.datetime.LocalTime(10, 15), place = "ABC 100", travelMinutes = 20)
    val next = Commitments(listOf(lecture), emptyList(), zone.toKotlinTimeZone(), rules).next(now.atZone(zone).toInstant().toKotlinInstant())!!
    compose.setContent { WaypointTheme { Figures(listOf(nextCommitmentFigure(next, now))) } }
    compose.onNodeWithText("9:00 AM").assertExists()
    compose.onNodeWithText("next: CS 101  ·  leave by 8:40 AM").assertExists()
  }

  @Test
  fun overlapping_blocks_on_a_phone_leave_one_readable_and_put_the_rest_behind_more() {
    val wednesday = sunday.plusDays(3)
    val lecture = ScheduleEntry("4", "CS 101", EventType.Class, kdays(DayOfWeek.WEDNESDAY), kotlinx.datetime.LocalTime(14, 0), kotlinx.datetime.LocalTime(15, 0), place = "ABC 100")
    val occurrences = listOf(stored(5, "Study group", EventType.Event, wednesday, LocalTime.of(14, 30)))
    val commitments = Commitments(listOf(lecture), occurrences.mapNotNull { it.toCommitment(CalendarInfo(1, "c", "Family", "calendar.example.com")) }, zone.toKotlinTimeZone(), rules)
    val items = listOf(Item(11, ItemKind.Reminder, "Call the made-up office", wednesday, LocalTime.of(14, 15)))
    var done: Pair<Long, Boolean>? = null
    compose.setContent {
      WaypointTheme {
        WeekContent(build(sunday, items, commitments, occurrences, now, zone), now, actions = WeekActions(setDone = { o, d -> done = o.id to d }))
      }
    }
    // A phone's day column holds one block; the other two wait behind +2, soonest first.
    compose.onNodeWithTag(WeekTags.block("CS 101")).assertExists()
    compose.onNodeWithTag(WeekTags.block("Study group")).assertDoesNotExist()
    compose.onNodeWithTag(WeekTags.more(wednesday)).performScrollTo().assertTextEquals("+2").performClick()
    compose.onNodeWithTag(WeekTags.moreEntry("Call the made-up office")).assertExists()
    compose.onNodeWithTag(WeekTags.moreEntry("Study group")).performClick()
    compose.onNodeWithText("Mark done").performClick()
    assertEquals(5L to true, done)
  }

  @Test
  fun a_calendar_shift_offers_what_is_this_and_hidden_or_typed_in_ones_are_not_on_the_page() {
    var corrected: Pair<Long, EventType?>? = null
    compose.setContent { WaypointTheme { WeekContent(view(), now, actions = WeekActions(correct = { o, t -> corrected = o.id to t })) } }
    compose.onNodeWithTag(WeekTags.block("Opening")).performScrollTo().performClick()
    compose.onNodeWithText("Mark done").assertDoesNotExist()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.todo.TodoTags.WHAT_IS_THIS).performClick()
    compose.onNodeWithText("Hide this series").assertExists()
    compose.onNodeWithText("Work shift").assertExists()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.todo.TodoTags.type(EventType.Event)).performClick()
    assertEquals(1L to EventType.Event, corrected)
  }

  @Test
  fun a_hidden_series_and_an_event_shown_as_a_typed_item_leave_the_week() {
    val lunch = stored(3, "Lunch with Sam", EventType.Event, sunday.plusDays(4), LocalTime.of(12, 0))
    val opening = stored(1, "Opening", EventType.Shift, sunday.plusDays(6), LocalTime.of(10, 0), 6)
    val occurrences = listOf(lunch.copy(matchedItemId = 10), opening.copy(hidden = true))
    val calendar = CalendarInfo(1, "c", "Family", "calendar.example.com", usually = EventType.Shift)
    val commitments = Commitments(emptyList(), occurrences.mapNotNull { it.toCommitment(calendar) }, zone.toKotlinTimeZone(), rules)
    val week = build(sunday, emptyList(), commitments, occurrences, now, zone)
    compose.setContent { WaypointTheme { WeekContent(week, now) } }
    compose.onNodeWithTag(WeekTags.block("Lunch with Sam")).assertDoesNotExist()
    compose.onNodeWithTag(WeekTags.block("Opening")).assertDoesNotExist()
  }

  @Test
  fun a_calendar_event_offers_remind_me_before() {
    var picked: Pair<Long, Int?>? = null
    compose.setContent {
      WaypointTheme {
        WeekContent(view(), now, actions = WeekActions(remindBefore = { o, minutes -> picked = o.id to minutes }, seriesRemindBefore = { 15 }))
      }
    }
    compose.onNodeWithTag(WeekTags.block("Opening")).performScrollTo().performClick()
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.todo.TodoTags.REMIND_BEFORE).performClick()
    compose.onNodeWithText("1 hour").assertExists()
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("No reminder")).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.todo.TodoTags.remind(-1)).performClick()
    assertEquals(1L to -1, picked)
  }

  @Test
  fun a_ten_minute_block_is_drawn_short_but_takes_taps_over_48dp_and_the_nearer_of_two_gets_the_tap() {
    val quiz = ScheduleEntry("21", "Made-up quiz", EventType.Class, kdays(DayOfWeek.WEDNESDAY), kotlinx.datetime.LocalTime(15, 0), kotlinx.datetime.LocalTime(15, 10))
    val lab = ScheduleEntry("22", "Made-up lab", EventType.Class, kdays(DayOfWeek.WEDNESDAY), kotlinx.datetime.LocalTime(15, 20), kotlinx.datetime.LocalTime(15, 30))
    val commitments = Commitments(listOf(quiz, lab), emptyList(), zone.toKotlinTimeZone(), rules)
    var edited: Long? = null
    compose.setContent { WaypointTheme { WeekContent(build(sunday, emptyList(), commitments, emptyList(), now, zone), now, actions = WeekActions(editEntry = { edited = it })) } }

    val touch = compose.onNodeWithTag(WeekTags.block("Made-up quiz")).performScrollTo().getBoundsInRoot()
    val drawn = compose.onNodeWithTag(WeekTags.drawn("Made-up quiz"), useUnmergedTree = true).getBoundsInRoot()
    // Drawn at its real length, 10 minutes of a 48dp hour, but its touch area is 48dp each way.
    assertTrue("drawn ${drawn.height}", (drawn.height - 8.dp).value.let { it > -0.5f && it < 0.5f })
    assertTrue("touch height ${touch.height}", touch.height >= 48.dp - 0.5.dp)
    assertTrue("touch width ${touch.width}", touch.width >= 48.dp - 0.5.dp)
    assertTrue(touch.top < drawn.top && touch.bottom > drawn.bottom)
    // Still one button, read out as before.
    compose.onNodeWithTag(WeekTags.block("Made-up quiz")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assertContentDescriptionContains("Made-up quiz", substring = true)

    // A tap just above where the quiz is drawn, inside its touch area, opens it.
    tapAt(drawn.left + drawn.width / 2, drawn.top - 6.dp)
    compose.onNodeWithText("Edit").performClick()
    assertEquals(21L, edited)

    // Between the quiz and the lab, 8dp apart, each side of the middle opens the nearer one.
    val labDrawn = compose.onNodeWithTag(WeekTags.drawn("Made-up lab"), useUnmergedTree = true).getBoundsInRoot()
    tapAt(drawn.left + drawn.width / 2, drawn.bottom + 2.dp)
    compose.onNodeWithText("Edit").performClick()
    assertEquals(21L, edited)
    tapAt(labDrawn.left + labDrawn.width / 2, labDrawn.top - 2.dp)
    compose.onNodeWithText("Edit").performClick()
    assertEquals(22L, edited)
    // And just below the lab, too.
    tapAt(labDrawn.left + labDrawn.width / 2, labDrawn.bottom + 10.dp)
    compose.onNodeWithText("Edit").performClick()
    assertEquals(22L, edited)
  }

  /** Taps the screen at a point in the root's dp, wherever the nodes are, as a finger would. */
  private fun tapAt(x: Dp, y: Dp) {
    compose.onRoot().performTouchInput { click(Offset(x.toPx(), y.toPx())) }
    compose.waitForIdle()
  }
}
