package io.github.dl4p1n.waypoint.ui.edit

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The add screen's Add, pressed twice before the first one has finished saving, and a dose's Took it in its menu. All the data is made up. */
@RunWith(AndroidJUnit4::class)
class EditSaveTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var repo: TodoRepository
  private lateinit var doses: DoseRepository

  @Before
  fun open() {
    val db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { today.atTime(10, 0) })
    doses = DoseRepository(db, Now { today.atTime(10, 0) })
  }

  @Test
  fun a_double_tap_on_add_makes_one_item() {
    var closed = false
    val viewModel = EditViewModel(repo, doses, MessageBus(), 0)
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
  fun a_form_android_ended_the_app_over_is_filled_in_again() {
    val saved = SavedStateHandle()
    EditViewModel(repo, doses, MessageBus(), 0, saved).run {
      edit { it.copy(title = "Made up errand") }
      setDate(kotlinx.datetime.LocalDate(2026, 11, 5))
    }
    val back = EditViewModel(repo, doses, MessageBus(), 0, saved).state.value
    assertEquals("Made up errand", back.draft.title)
    assertEquals(kotlinx.datetime.LocalDate(2026, 11, 5), back.draft.date)
  }

  @Test
  fun an_edit_android_ended_the_app_over_keeps_what_changed_elsewhere_too() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    val saved = SavedStateHandle()
    val first = EditViewModel(repo, doses, MessageBus(), item.id, saved)
    compose.waitUntil(5_000) { first.state.value.loaded }
    first.edit { it.copy(title = "Made up errand, longer") }
    runBlocking { repo.reschedule(item.id, today.plusDays(3)) }

    val second = EditViewModel(repo, doses, MessageBus(), item.id, saved)
    compose.waitUntil(5_000) { second.state.value.loaded }
    assertEquals("Made up errand, longer", second.state.value.draft.title)
    assertEquals(kotlinx.datetime.LocalDate(2026, 11, 5), second.state.value.draft.date)
  }

  @Test
  fun add_is_turned_off_while_it_saves() {
    val viewModel = EditViewModel(repo, doses, MessageBus(), 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = {}) } }
    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up errand")
    compose.mainClock.autoAdvance = false

    compose.runOnUiThread { viewModel.save() }
    compose.mainClock.advanceTimeByFrame()

    compose.onNodeWithTag(EditTags.SAVE).assertIsNotEnabled()
  }

  @Test
  fun took_it_in_the_menu_records_a_dose_once_for_its_day() {
    val pill = runBlocking { repo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today, LocalTime.of(8, 0), recurrence = Recurrence(RecurrenceUnit.Day))) }
    runBlocking { doses.setDose(pill.id, true) }
    val bus = MessageBus()
    var closed = false
    val viewModel = EditViewModel(repo, doses, bus, pill.id)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }
    compose.waitUntil(5_000) { viewModel.state.value.loaded }

    compose.onNodeWithContentDescription("More for Made up vitamin").performClick()
    compose.onNodeWithText("Took it").performClick()

    compose.waitUntil(5_000) { closed }
    assertEquals(listOf("2026-11-02"), runBlocking { doses.taken(pill.id) }.map { it.dueOn.toString() })
    assertEquals(today.plusDays(1), runBlocking { repo.find(pill.id) }!!.dueDate)
    assertTrue(runBlocking { doses.reply("did I take my vitamin?") }!!.startsWith("Yes, at 10:00 AM"))
  }
  @Test
  fun a_dose_taken_while_the_form_is_open_stays_taken_after_save() {
    val pill = runBlocking { repo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today, LocalTime.of(8, 0), recurrence = Recurrence(RecurrenceUnit.Day))) }
    runBlocking { doses.setDose(pill.id, true) }
    val bus = MessageBus()
    var closed = false
    val viewModel = EditViewModel(repo, doses, bus, pill.id)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }
    compose.waitUntil(5_000) { viewModel.state.value.loaded }

    // Took it on its notification while the form is open.
    runBlocking { doses.take(pill.id) }
    compose.runOnUiThread {
      viewModel.edit { it.copy(title = "Made up vitamin D") }
      viewModel.save()
    }

    compose.waitUntil(5_000) { closed }
    val saved = runBlocking { repo.find(pill.id) }!!
    assertEquals("Made up vitamin D", saved.title)
    assertEquals(today.plusDays(1), saved.dueDate)
    assertEquals(listOf("2026-11-02"), runBlocking { doses.taken(pill.id) }.map { it.dueOn.toString() })
  }
}
