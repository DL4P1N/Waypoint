package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the top of To do shows, as the PC's ShowSuggestion and ShowRowActions decide it. */
class SuggestionCardTest {
  private val now = Made.now
  private val habits = SuggestionHabits.DEFAULTS

  @Test
  fun the_card_shows_one_pick_and_the_rows_start_steps_aside() {
    val shown = SuggestionCard.shown(listOf(Made.item("Email the made-up club", inDays = 1)), now, emptySet(), emptySet(), habits, session = null)
    assertEquals("Email the made-up club", shown.pick!!.item.title)
    assertEquals("Due tomorrow", shown.pick!!.reason)
    assertTrue(shown.showsCard)
    assertFalse(shown.showsStart)
  }

  @Test
  fun with_nothing_to_suggest_there_is_no_card_and_start_comes_back() {
    val shown = SuggestionCard.shown(emptyList(), now, emptySet(), emptySet(), habits, session = null)
    assertFalse(shown.showsCard)
    assertTrue(shown.showsStart)
  }

  @Test
  fun while_an_event_is_going_the_card_says_until_when() {
    val event = Made.item("Made-up study group", ItemKind.Event, 0, LocalTime.of(9, 30)).copy(endTime = LocalTime.of(11, 0))
    val shown = SuggestionCard.shown(listOf(event, Made.item("Paper", ItemKind.Deadline, 1)), now, emptySet(), emptySet(), habits, session = null)
    assertNull(shown.pick)
    assertEquals("Made-up study group until 11:00 AM. A suggestion will be here after.", shown.busyLine)
    assertTrue(shown.showsCard)
  }

  @Test
  fun while_a_session_is_going_its_card_shows_in_place_of_the_suggestion_and_start() {
    val going = Session(id = 4, itemId = 1, taskTitle = "Paper", action = "Open the made-up outline", status = SessionStatus.Active, startedAt = now, method = "todo")
    val shown = SuggestionCard.shown(listOf(Made.item("Paper", ItemKind.Deadline, 1)), now, emptySet(), emptySet(), habits, session = going)
    assertFalse(shown.showsCard)
    assertEquals(going, shown.session)
    assertFalse(shown.showsStart)
  }

  @Test
  fun skipped_and_declined_items_give_way() {
    val first = Made.item("First")
    val second = Made.item("Second", inDays = 1)
    assertEquals("Second", SuggestionCard.shown(listOf(first, second), now, setOf(ItemRefs.of(first)), emptySet(), habits, null).pick!!.item.title)
    assertEquals("Second", SuggestionCard.shown(listOf(first, second), now, emptySet(), setOf(ItemRefs.of(first)), habits, null).pick!!.item.title)
  }

  @Test
  fun the_rows_start_takes_the_soonest_thing_that_can_be_started() {
    val chore = Made.item("Weekly chore", inDays = -1, recurs = Recurrence(RecurrenceUnit.Week))
    val event = Made.item("Made-up party", ItemKind.Event, 0, LocalTime.of(18, 0))
    val later = Made.item("Later", inDays = 3)
    val reminder = Made.item("Call the made-up shop", ItemKind.Reminder, 1, LocalTime.of(9, 0))
    assertEquals("Call the made-up shop", SuggestionCard.rowStart(listOf(chore, event, later, reminder))!!.title)
    assertNull(SuggestionCard.rowStart(listOf(chore, event)))
  }
}
