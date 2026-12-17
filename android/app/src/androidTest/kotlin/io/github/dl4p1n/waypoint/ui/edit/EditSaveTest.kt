package io.github.dl4p1n.waypoint.ui.edit

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The add screen's Add, pressed twice before the first one has finished saving. All the data is made up. */
@RunWith(AndroidJUnit4::class)
class EditSaveTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var repo: TodoRepository

  @Before
  fun open() {
    val db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { today.atTime(10, 0) })
  }

  @Test
  fun a_double_tap_on_add_makes_one_item() {
    var closed = false
    val viewModel = EditViewModel(repo, MessageBus(), 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }
    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up errand")

    // Both presses land before the first save is written.
    compose.runOnUiThread {
      viewModel.save()
      viewModel.save()
    }

    compose.waitUntil(5_000) { closed }
    assertEquals(listOf("Made up errand"), runBlocking { repo.observeList().first() }.map { it.title })
  }

  @Test
  fun add_is_turned_off_while_it_saves() {
    val viewModel = EditViewModel(repo, MessageBus(), 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = {}) } }
    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up errand")
    compose.mainClock.autoAdvance = false

    compose.runOnUiThread { viewModel.save() }
    compose.mainClock.advanceTimeByFrame()

    compose.onNodeWithTag(EditTags.SAVE).assertIsNotEnabled()
  }
}
