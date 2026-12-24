package io.github.dl4p1n.waypoint.ui.card

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardRules
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.ui.session.SaveSpotForm
import io.github.dl4p1n.waypoint.ui.session.SaveSpotTags
import io.github.dl4p1n.waypoint.ui.session.SessionCard
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The card, session card and Save my spot screens on the emulator. */
@RunWith(AndroidJUnit4::class)
class ReminderCardScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private val now = today.atTime(10, 0)

  private fun plan(kind: ItemKind, title: String, followUp: Boolean = false) =
    CardRules.plan(Item(1, kind, title, today, LocalTime.of(10, 0)), null, followUp, null, today, null, now)

  @Test
  fun a_task_card_shows_its_kind_title_every_button_in_order_and_save_my_spot_first() {
    val pressed = mutableListOf<CardButton>()
    var spotAsked = false
    compose.setContent {
      WaypointTheme { ReminderCard(plan(ItemKind.Task, "Email the made up advisor"), true, null, { pressed += it }, { spotAsked = true }) }
    }

    compose.onNodeWithText("Task").assertIsDisplayed()
    compose.onNodeWithText("Email the made up advisor").assertIsDisplayed()
    compose.onNodeWithText("Today 10:00 AM").assertIsDisplayed()
    listOf("Start", "Done", "10 more minutes", "Skip").forEach { compose.onNodeWithText(it).assertIsDisplayed() }

    compose.onNodeWithText("10 more minutes").performClick()
    compose.onNodeWithText("Skip").performClick()
    compose.onNodeWithText("Save my spot first").performClick()

    assertEquals(listOf(CardButton.MoreTime, CardButton.Skip), pressed)
    assertEquals(true, spotAsked)
  }

  @Test
  fun an_exam_card_has_no_done_and_a_follow_up_has_no_more_time() {
    var followUp by mutableStateOf(false)
    compose.setContent { WaypointTheme { ReminderCard(plan(ItemKind.Exam, "Made up midterm", followUp), false, null, {}, {}) } }

    compose.onNodeWithText("Exam").assertIsDisplayed()
    compose.onAllNodesWithText("Done").assertCountEquals(0)
    compose.onNodeWithText("10 more minutes").assertIsDisplayed()
    compose.onAllNodesWithText("Save my spot first").assertCountEquals(0)

    followUp = true
    compose.onAllNodesWithText("10 more minutes").assertCountEquals(0)
    compose.onNodeWithText("Start").assertIsDisplayed()
    compose.onNodeWithText("Skip").assertIsDisplayed()
  }

  @Test
  fun a_plain_reminder_card_keeps_done_and_not_now() {
    compose.setContent { WaypointTheme { ReminderCard(plan(ItemKind.Reminder, "Stretch"), false, "Saved your spot on Made up essay.", {}, {}) } }

    compose.onNodeWithText("Reminder").assertIsDisplayed()
    compose.onNodeWithText("Done").assertIsDisplayed()
    compose.onNodeWithText("Not now").assertIsDisplayed()
    compose.onAllNodesWithText("Start").assertCountEquals(0)
    compose.onNodeWithText("Saved your spot on Made up essay.").assertIsDisplayed()
  }

  private fun session(status: SessionStatus = SessionStatus.Active, begun: Boolean = false) =
    Session(
      id = 1,
      itemId = 1,
      taskTitle = "Write the made up essay",
      action = "Open it and look at it for ten seconds",
      status = status,
      startedAt = now,
      begunAt = if (begun) now else null,
      method = Activation.TODO_METHOD,
      resource = "https://docs.example.com/essay",
    )

  @Test
  fun the_session_card_offers_did_it_smaller_pause_end_and_two_minutes_once_begun() {
    val pressed = mutableListOf<String>()
    var shown by mutableStateOf(session())
    compose.setContent {
      WaypointTheme {
        SessionCard(shown, true, { pressed += "did" }, { pressed += "smaller" }, { pressed += "pause" }, { pressed += "end" }, { pressed += "trial" }, {}, { pressed += it })
      }
    }

    compose.onNodeWithText("Write the made up essay").assertIsDisplayed()
    compose.onNodeWithText("Open it and look at it for ten seconds").assertIsDisplayed()
    compose.onAllNodesWithText("Try 2 minutes").assertCountEquals(0)
    listOf("Did it", "Make it smaller", "Pause", "End", "Open the work").forEach { compose.onNodeWithText(it).performClick() }
    assertEquals(listOf("did", "smaller", "pause", "end", "https://docs.example.com/essay"), pressed)

    shown = session(begun = true)
    compose.onNodeWithText("Try 2 minutes").performClick()
    assertEquals("trial", pressed.last())
  }

  @Test
  fun a_paused_session_offers_to_pick_it_up() {
    var pickedUp = false
    compose.setContent { WaypointTheme { SessionCard(session(SessionStatus.Paused), true, {}, {}, {}, {}, {}, { pickedUp = true }, {}) } }

    compose.onAllNodesWithText("Did it").assertCountEquals(0)
    compose.onNodeWithText("Pick up where I left off").performClick()
    compose.onNodeWithText("End").assertIsDisplayed()
    assertEquals(true, pickedUp)
  }

  @Test
  fun after_this_comes_back_with_start_and_not_now() {
    val pressed = mutableListOf<String>()
    compose.setContent { WaypointTheme { AfterThisCard("Write the made up essay", { pressed += "start" }, { pressed += "not now" }) } }

    compose.onNodeWithText("Earlier you meant to: Write the made up essay").assertIsDisplayed()
    compose.onNodeWithText("Start").performClick()
    compose.onNodeWithText("Not now").performClick()
    assertEquals(listOf("start", "not now"), pressed)
  }

  @Test
  fun a_spot_saved_with_no_next_step_can_be_answered_on_the_card() {
    val answers = mutableListOf<String>()
    var said: String? = null
    compose.setContent {
      WaypointTheme {
        ReminderCard(
          plan(ItemKind.Task, "Email the made up advisor"),
          false,
          "Saved your spot on Made up essay. What's the next thing to do when you come back?",
          {},
          {},
          askNext = { next -> answers += next; "Saved. Next time on Made up essay: $next" },
          onNextSaved = { said = it },
        )
      }
    }

    compose.onNodeWithText("Next step").assertIsDisplayed()
    compose.onNodeWithTag(SaveSpotTags.NEXT_ANSWER).performTextInput("Write the topic sentence")
    compose.onNode(hasText("Save") and hasClickAction()).performClick()
    compose.waitForIdle()
    assertEquals(listOf("Write the topic sentence"), answers)
    assertEquals("Saved. Next time on Made up essay: Write the topic sentence", said)
  }

  @Test
  fun save_my_spot_keeps_what_was_typed_when_the_screen_is_made_again() {
    val restoring = StateRestorationTester(compose)
    restoring.setContent { WaypointTheme { SaveSpotForm("Made up essay", save = { null }, onCancel = {}) } }
    compose.onNodeWithTag("Stopped at").performTextInput("second paragraph")
    compose.onNodeWithTag("Next step").performTextInput("write the ending")

    restoring.emulateSavedInstanceStateRestore()

    compose.onNodeWithTag("Stopped at").assertTextContains("second paragraph")
    compose.onNodeWithTag("Next step").assertTextContains("write the ending")
  }

  @Test
  fun save_my_spot_opens_with_what_was_typed_before_it_was_closed_from_outside() {
    var draft: SpotForm? = null
    var open by mutableStateOf(true)
    compose.setContent {
      WaypointTheme { if (open) SaveSpotForm("Made up essay", save = { null }, onCancel = {}, draft = draft, onTyped = { draft = it }) }
    }
    compose.onNodeWithTag("Stopped at").performTextInput("second paragraph")
    compose.waitForIdle()

    open = false
    compose.waitForIdle()
    open = true
    compose.waitForIdle()

    compose.onNodeWithTag("Stopped at").assertTextContains("second paragraph")
    assertEquals("Made up essay", draft?.project)
  }

  @Test
  fun save_my_spot_asks_for_something_then_hands_over_the_form() {
    val saved = mutableListOf<SpotForm>()
    compose.setContent {
      WaypointTheme {
        SaveSpotForm("Made up essay", save = { form -> if (form.stopped.isBlank()) "Write where you stopped or what's next, then save." else null.also { saved += form } }, onCancel = {})
      }
    }

    listOf("Project", "Stopped at", "Next step", "Links, one per line, optional", "Loose thoughts, one per line, optional").forEach {
      compose.onNodeWithText(it).assertIsDisplayed()
    }
    compose.onNode(hasText("Save") and hasClickAction()).performClick()
    compose.onNodeWithText("Write where you stopped or what's next, then save.").assertIsDisplayed()

    compose.onNodeWithTag("Stopped at").performTextInput("second paragraph")
    compose.onNode(hasText("Save") and hasClickAction()).performClick()
    compose.waitForIdle()
    assertEquals("second paragraph", saved.single().stopped)
    assertEquals("Made up essay", saved.single().project)
  }
}
