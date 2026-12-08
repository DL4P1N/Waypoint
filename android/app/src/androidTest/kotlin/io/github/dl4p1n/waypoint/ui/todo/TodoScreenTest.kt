package io.github.dl4p1n.waypoint.ui.todo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.After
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

  @After fun close() = db.close()

  private fun show() {
    val viewModel = TodoViewModel(repo, MemoryPrefs)
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}) } }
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
  fun hide_done_takes_done_rows_off_the_list() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)).also { repo.finish(it.id) } }
    show()

    compose.onNodeWithText("Made up errand").assertExists()
    compose.onNodeWithText("Hide 1 done").performClick()

    compose.waitUntil(5_000) { compose.onAllNodesWithTextCount("Made up errand") == 0 }
    assertTrue(MemoryPrefs.hideDone)
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertDoesNotExist()
  }

  private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onAllNodesWithTextCount(text: String) =
    onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
}
