package io.github.dl4p1n.waypoint.ui.todo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TodoScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository

  private object MemoryPrefs : ListPrefs {
    override var hideDone = false
  }

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { today.atTime(10, 0) })
    MemoryPrefs.hideDone = false
  }

  // The in-memory database isn't closed here: the screen and its ViewModel outlive @After until the rule tears the
  // activity down, and closing it under them fails their last reads. It goes away with the test.

  private fun show() {
    val viewModel = TodoViewModel(repo, MemoryPrefs)
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}, bottomBar = { CaptureBar(onAdd = viewModel::capture) }) } }
  }

  @Test
  fun an_empty_list_says_nothing_here_yet() {
    show()

    compose.onNodeWithText("Nothing here yet.").assertExists()
  }

  @Test
  fun the_checkbox_finishes_an_item_and_undo_brings_it_back() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    show()

    compose.onNodeWithText("Today").assertExists()
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertIsOff().performClick()

    compose.waitUntil(5_000) { runBlocking { repo.find(item.id)!!.done } }
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertIsOn()
    compose.onNodeWithText("Marked Made up errand done").assertExists()
    compose.onNodeWithText("Hide 1 done").assertExists()

    compose.onNodeWithText("Undo").performClick()

    compose.waitUntil(5_000) { runBlocking { !repo.find(item.id)!!.done } }
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertIsOff()
    assertFalse(runBlocking { repo.find(item.id)!!.done })
  }

  @Test
  fun quick_capture_adds_a_reminder_for_tomorrow_and_says_so() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("call the made up dentist tomorrow 3pm")
    compose.onNodeWithTag(TodoTags.CAPTURE_SEND).performClick()

    compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Call the made up dentist") == 1 }
    compose.onNodeWithText("Tomorrow").assertExists()
    compose.onNodeWithText("3:00 PM").assertExists()
    compose.onNodeWithText("Added Call the made up dentist to To do, for Tue, Nov 3 at 3:00 PM").assertExists()
    compose.onNodeWithTag(TodoTags.CAPTURE).assert(typed(""))
    val added = runBlocking { db.items().find(1)!!.toItem() }
    assertEquals(ItemKind.Reminder, added.kind)
    assertEquals(today.plusDays(1), added.dueDate)
  }

  @Test
  fun quick_capture_keeps_a_line_it_cannot_read_and_says_how_to_write_it() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("party 13/45")
    compose.onNodeWithTag(TodoTags.CAPTURE_SEND).performClick()

    compose.onNodeWithText("Try a day like today, tomorrow, friday, 11/14, or 2026-11-14.").assertExists()
    compose.onNodeWithTag(TodoTags.CAPTURE).assert(typed("party 13/45"))
    compose.onNodeWithText("Nothing here yet.").assertExists()
  }

  @Test
  fun undo_after_quick_capture_takes_it_back_off() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("buy stamps")
    compose.onNodeWithTag(TodoTags.CAPTURE_SEND).performClick()
    compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Buy stamps") == 1 }
    compose.onNodeWithText("Added Buy stamps to To do, with no date").assertExists()

    compose.onNodeWithText("Undo").performClick()

    compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Buy stamps") == 0 }
    compose.onNodeWithText("Nothing here yet.").assertExists()
  }

  @Test
  fun hide_done_takes_done_rows_off_the_list() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)).also { repo.finish(it.id) } }
    show()

    compose.onNodeWithText("Made up errand").assertExists()
    compose.onNodeWithText("Hide 1 done").performClick()

    compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Made up errand") == 0 }
    assertTrue(MemoryPrefs.hideDone)
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertDoesNotExist()
  }

  /** What's typed in a box, leaving out its placeholder. */
  private fun typed(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

  private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithTextCount(text: String) =
    onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
}
