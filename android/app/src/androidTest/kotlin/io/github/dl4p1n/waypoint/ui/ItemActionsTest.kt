package io.github.dl4p1n.waypoint.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.data.toItem
import io.github.dl4p1n.waypoint.ui.edit.EditRoute
import io.github.dl4p1n.waypoint.ui.edit.EditTags
import io.github.dl4p1n.waypoint.ui.edit.EditViewModel
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.ItemMenu
import io.github.dl4p1n.waypoint.ui.common.PickDayTags
import kotlinx.coroutines.flow.first
import io.github.dl4p1n.waypoint.ui.todo.ListPrefs
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import io.github.dl4p1n.waypoint.ui.todo.TodoRoute
import io.github.dl4p1n.waypoint.ui.todo.TodoTags
import io.github.dl4p1n.waypoint.ui.todo.TodoViewModel
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.extras.FeedbackRepository
import io.github.dl4p1n.waypoint.ui.todo.TodoExtras
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlinx.datetime.toKotlinLocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The row menu's actions with their Undo, and the add and edit screen. */
@RunWith(AndroidJUnit4::class)
class ItemActionsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var doses: DoseRepository
  private val bus = MessageBus()

  private object MemoryPrefs : ListPrefs {
    override var hideDone = false
  }

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { today.atTime(10, 0) })
    doses = DoseRepository(db, Now { today.atTime(10, 0) })
  }

  // The in-memory database isn't closed here: the screen and its ViewModel outlive @After until the rule tears the
  // activity down, and closing it under them fails their last reads. It goes away with the test.

  private fun showList() {
    val viewModel = TodoViewModel(repo, MemoryPrefs, bus)
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}, menu = { ItemMenu(it, viewModel) }) } }
  }

  private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

  private fun find(id: Long) = runBlocking { repo.find(id)!! }

  @Test
  fun delete_from_the_menu_and_undo_brings_it_back() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Delete").performClick()

    compose.waitUntil(5_000) { count("Deleted Made up errand") == 1 }
    compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag(TodoTags.checkbox(item.id))).fetchSemanticsNodes().isEmpty() }
    assertTrue(find(item.id).canceled)

    compose.onNodeWithText("Undo").performClick()

    compose.waitUntil(5_000) { !find(item.id).canceled }
    compose.waitUntil(5_000) { count("Made up errand") == 1 }
  }

  @Test
  fun reschedule_to_tomorrow_says_where_it_went_and_undo_moves_it_back() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(15, 30))) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Reschedule").performClick()
    compose.onNodeWithText("Tomorrow").performClick()

    compose.waitUntil(5_000) { count("Moved Made up call to Tue, Nov 3 3:30 PM") == 1 }
    assertEquals(today.plusDays(1), find(item.id).dueDate)

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { find(item.id).dueDate == today }
  }

  @Test
  fun start_now_and_a_tiny_step_start_on_the_row_and_the_paused_one_offers_to_pick_it_up() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    val started = mutableListOf<Pair<Long, Boolean>>()
    var paused by mutableStateOf(false)
    val viewModel = TodoViewModel(repo, MemoryPrefs, bus)
    compose.setContent {
      WaypointTheme { TodoRoute(viewModel, onOpen = {}, menu = { row -> ItemMenu(row, viewModel, onStart = { it, tiny -> started += it.id to tiny }, paused = paused) }) }
    }

    compose.waitUntil(5_000) { count("Made up errand") == 1 }
    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    assertEquals(0, count("Pick up where I left off"))
    compose.onNodeWithText("Start now").performClick()
    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Start with a tiny step").performClick()
    compose.runOnIdle { paused = true }
    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Pick up where I left off").performClick()

    compose.runOnIdle { assertEquals(listOf(item.id to false, item.id to true, item.id to false), started) }
  }

  @Test
  fun rename_from_the_menu() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errnd")) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Rename").performClick()
    compose.onNodeWithTag(TodoTags.DIALOG_FIELD).performTextClearance()
    compose.onNodeWithTag(TodoTags.DIALOG_FIELD).performTextInput("Made up errand")
    compose.onNode(hasText("Rename") and hasClickAction()).performClick()

    compose.waitUntil(5_000) { count("Renamed to Made up errand") == 1 }
    assertEquals("Made up errand", find(item.id).title)
  }

  @Test
  fun stop_reminders_from_the_menu() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(15, 0), repeatMinutes = 30)) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Stop reminders").performClick()

    compose.waitUntil(5_000) { count("No more reminders for Made up call") == 1 }
    assertTrue(runBlocking { repo.remindersFor(item.id) }.isEmpty())
  }

  @Test
  fun a_done_item_offers_reopen_copy_title_and_delete() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)).also { repo.finish(it.id) } }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()

    compose.onNodeWithText("Reopen").assertExists()
    compose.onNodeWithText("Copy title").assertExists()
    compose.onNodeWithText("Delete").assertExists()
    compose.onNodeWithText("Reschedule").assertDoesNotExist()
    compose.onNodeWithText("Reopen").performClick()

    compose.waitUntil(5_000) { count("Made up errand is back on the list") == 1 }
    assertTrue(!find(item.id).done)
  }

  @Test
  fun the_add_screen_says_what_is_missing_in_the_pcs_words() {
    var closed = false
    val viewModel = EditViewModel(repo, doses, bus, 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }

    compose.onNodeWithTag(EditTags.SAVE).performClick()

    compose.onNodeWithText("It needs a title.").assertExists()
    assertTrue(!closed)
  }

  @Test
  fun the_add_screen_adds_a_reminder_for_today_with_a_reminder_before() {
    var closed = false
    val viewModel = EditViewModel(repo, doses, bus, 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }

    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up call")
    compose.onNodeWithText("Reminder").performClick()
    compose.onNodeWithText("Tomorrow").performClick()
    compose.onNodeWithText("Keep reminding me until done").performScrollTo().performClick()
    compose.onNodeWithTag(EditTags.SAVE).performClick()

    compose.waitUntil(5_000) { closed }
    val item = runBlocking { db.items().find(1)!!.toItem() }
    assertEquals(ItemKind.Reminder, item.kind)
    assertEquals(today.plusDays(1), item.dueDate)
    assertEquals(30, item.repeatMinutes)
    assertEquals(listOf(today.plusDays(1).atTime(9, 0)), runBlocking { repo.remindersFor(item.id) }.map { it.at })
  }

  @Test
  fun the_edit_screen_saves_changes() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand")) }
    var closed = false
    val viewModel = EditViewModel(repo, doses, bus, item.id)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = { closed = true }) } }

    compose.onNodeWithText("Deadline").performClick()
    compose.onNodeWithText("Weeks").performScrollTo().performClick()
    compose.onNodeWithTag(EditTags.SAVE).performClick()

    compose.waitUntil(5_000) { closed }
    val saved = find(item.id)
    assertEquals(ItemKind.Deadline, saved.kind)
    assertEquals(today, saved.dueDate)
    assertEquals("Every week", saved.recurrence?.label)
  }

  @Test
  fun a_reminder_time_already_gone_is_refused() {
    val viewModel = EditViewModel(repo, doses, bus, 0)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = {}) } }

    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up call")
    compose.onNodeWithText("Today").performClick()
    compose.onNodeWithText("1 hour before").performScrollTo().performClick()
    compose.onNodeWithTag(EditTags.SAVE).performClick()

    // With no time it's due at 9:00, so an hour before was 8:00, and it's 10:00 now.
    compose.onNodeWithText("That reminder time has already passed.").assertExists()
  }

  @Test
  fun an_open_item_offers_the_pcs_menu_words() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()

    for (word in listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy title", "Delete")) compose.onNodeWithText(word).assertExists()
    compose.onNodeWithText("Mark done").performClick()
    compose.waitUntil(5_000) { find(item.id).done }
  }

  @Test
  fun pick_a_date_moves_an_item_to_the_day_and_time_picked() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Task, "Made up errand", today)) }
    showList()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Reschedule").performClick()
    compose.onNodeWithText("Pick a date...").performClick()
    compose.onNodeWithTag(PickDayTags.day(today.plusDays(4))).performClick()
    compose.onNodeWithTag(PickDayTags.TIME).performTextInput("half past")
    compose.onNode(hasText("Move") and hasClickAction()).performClick()
    compose.onNodeWithText("Try a time like 5:30 PM.").assertExists()

    compose.onNodeWithTag(PickDayTags.TIME).performTextClearance()
    compose.onNodeWithTag(PickDayTags.TIME).performTextInput("5:30 pm")
    compose.onNode(hasText("Move") and hasClickAction()).performClick()

    compose.waitUntil(5_000) { find(item.id).dueDate == today.plusDays(4) }
    assertEquals(LocalTime.of(17, 30), find(item.id).dueTime)
    compose.waitUntil(5_000) { count("Moved Made up errand to Fri, Nov 6 5:30 PM") == 1 }
  }

  @Test
  fun the_edit_screen_adds_steps_by_hand() {
    val item = runBlocking { repo.add(Item(0, ItemKind.Deadline, "Made up essay", today)) }
    val viewModel = EditViewModel(repo, doses, bus, item.id)
    compose.setContent { WaypointTheme { EditRoute(viewModel, onClose = {}) } }

    compose.onNodeWithTag(EditTags.STEP).performScrollTo().performTextInput("Make an outline")
    compose.onNodeWithTag(EditTags.ADD_STEP).performClick()

    compose.waitUntil(5_000) { runBlocking { repo.observeList().first() }.any { it.parentItemId == item.id && it.title == "Make an outline" } }
    compose.waitUntil(5_000) { count("Make an outline") == 1 }
  }

  @Test
  fun marking_several_rows_done_keeps_a_dose_as_taken_and_undo_leaves_it() {
    val (dose, errand) =
      runBlocking {
        val dose = repo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today, LocalTime.of(8, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
        doses.setDose(dose.id, true)
        dose to repo.add(Item(0, ItemKind.Task, "Made up errand", today))
      }
    val clock = Now { today.atTime(10, 0) }
    val extras = TodoExtras(doses, WaitingStore(db, { clock.now().toKotlinLocalDateTime() }) {}, FeedbackRepository(db, clock))
    val viewModel = TodoViewModel(repo, MemoryPrefs, bus, extras = extras)
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}, menu = { ItemMenu(it, viewModel) }) } }
    compose.waitUntil(5_000) { viewModel.state.value.loaded }

    compose.runOnIdle {
      viewModel.longPressRow(find(dose.id))
      viewModel.longPressRow(find(errand.id))
    }
    compose.waitUntil(5_000) { viewModel.state.value.selectedItems.size == 2 }
    compose.runOnIdle { viewModel.finishSeveral() }

    compose.waitUntil(5_000) { count("Marked 2 done.") == 1 }
    assertTrue(find(errand.id).done)
    assertEquals(1, runBlocking { doses.taken(dose.id) }.size)

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { !find(errand.id).done }
    assertEquals("the dose stays taken", 1, runBlocking { doses.taken(dose.id) }.size)
  }
}
