package io.github.dl4p1n.waypoint.ui.lists

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.DatabaseIdling
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Lists page and an open list, on an in-memory database with made-up lists. */
@RunWith(AndroidJUnit4::class)
class ListsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var db: WaypointDatabase
  private lateinit var lists: ListsRepository
  private lateinit var viewModel: ListsViewModel

  @Before
  fun open() {
    // The rule waits for the database's queries, so the screen has what they read before it's looked at.
    db = DatabaseIdling.inMemory(ApplicationProvider.getApplicationContext(), compose)
    val now = Now { LocalDate.of(2026, 11, 2).atTime(10, 0) }
    lists = ListsRepository(db, TodoRepository(db, now), now)
    viewModel = ListsViewModel(lists)
  }

  // The in-memory database isn't closed here: the screen outlives @After until the rule tears the activity down.

  private fun list(name: String): ListOverview = runBlocking { lists.observeOverview().first().first { it.name == name } }

  private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

  private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithText(text: String) =
    onAllNodes(androidx.compose.ui.test.hasText(text))

  /** Opens a list, once the screen has read it. */
  private fun showList(name: String, onClose: () -> Unit = {}) {
    val id = list(name).id
    compose.setContent { WaypointTheme { ListRoute(viewModel, id, onClose) } }
    compose.waitUntil(5_000) { viewModel.lists.value?.any { it.id == id } == true }
    compose.waitForIdle()
  }

  /** Waits for a check box to show ticked, or not. */
  private fun waitForBox(entryId: Long, on: Boolean) =
    compose.waitUntil(5_000) {
      compose.onAllNodes(androidx.compose.ui.test.hasTestTag(ListsTags.checkbox(entryId)) and androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState, if (on) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off))
        .fetchSemanticsNodes().isNotEmpty()
    }

  @Test
  fun the_lists_page_shows_shopping_first_and_whats_left_and_opens_a_list() {
    runBlocking {
      lists.addToList("Packing", listOf("Sunscreen", "Hat"))
      lists.setDone(lists.observeOverview().first().first { it.name == "Packing" }.entries.first(), true)
    }
    var opened: Long? = null
    compose.setContent { WaypointTheme { ListsRoute(viewModel, onOpen = { opened = it }) } }

    waitFor("Packing")
    compose.onNodeWithText(Lists.SHOPPING).assertExists()
    // Each list shows its name over what's on it, and how many are left at its end.
    compose.onNodeWithText("Hat").assertExists()
    compose.onNodeWithTag(ListsTags.list(list("Packing").id)).assert(androidx.compose.ui.test.hasText("1 left", substring = true))
    compose.onNodeWithText("Packing").performClick()

    assertEquals(list("Packing").id, opened)
  }

  @Test
  fun a_new_list_is_named_then_opened() {
    var opened: Long? = null
    compose.setContent { WaypointTheme { ListsRoute(viewModel, onOpen = { opened = it }) } }

    compose.onNodeWithTag(ListsTags.NEW_LIST).performClick()
    compose.onNodeWithText(Lists.NEW_LIST).assertExists()
    compose.onNodeWithText(Lists.ADD).performClick()
    waitFor(Lists.NEEDS_A_NAME)

    compose.onNodeWithTag(ListsTags.NAME_FIELD).performTextInput("Packing")
    compose.onNodeWithText(Lists.ADD).performClick()

    compose.waitUntil(5_000) { opened != null }
    assertEquals(list("Packing").id, opened)
  }

  @Test
  fun add_item_then_check_it_off_then_start_over_with_undo() {
    runBlocking { lists.createList("Packing") }
    showList("Packing")

    waitFor(Lists.emptyText("Packing"))
    compose.onNodeWithTag(ListsTags.ADD_ITEM).performTextInput("Sunscreen")
    compose.onNodeWithTag(ListsTags.ADD_ITEM).performImeAction()
    waitFor("Sunscreen")

    val entry = list("Packing").entries.single()
    compose.onNodeWithTag(ListsTags.checkbox(entry.id)).assertIsOff().performClick()
    compose.waitUntil(5_000) { list("Packing").entries.single().done }
    waitForBox(entry.id, on = true)

    compose.onNodeWithTag(ListsTags.START_OVER).performClick()
    waitFor("Packing is ready. Start with: Sunscreen")
    compose.waitUntil(5_000) { !list("Packing").entries.single().done }

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { list("Packing").entries.single().done }
  }

  @Test
  fun checking_off_shopping_takes_it_off_with_undo() {
    runBlocking { lists.addEntry(Lists.SHOPPING, "Oat milk") }
    showList(Lists.SHOPPING)

    val entry = list(Lists.SHOPPING).entries.single()
    compose.onNodeWithTag(ListsTags.checkbox(entry.id)).performClick()

    waitFor("Checked off Oat milk")
    compose.waitUntil(5_000) { list(Lists.SHOPPING).entries.isEmpty() }
    compose.onNodeWithTag(ListsTags.START_OVER).assertDoesNotExist()
    compose.onNodeWithTag(ListsTags.LIST_OPTIONS).assertDoesNotExist()

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { list(Lists.SHOPPING).entries.isNotEmpty() }
  }

  @Test
  fun an_entry_moves_down_from_its_menu_and_is_deleted_with_undo() {
    runBlocking { lists.addToList("Packing", listOf("Sunscreen", "Hat")) }
    showList("Packing")

    compose.onNodeWithContentDescription("More for Sunscreen").performClick()
    compose.onNodeWithText(Lists.MOVE_UP).assertDoesNotExist()
    compose.onNodeWithText(Lists.MOVE_DOWN).performClick()
    compose.waitUntil(5_000) { list("Packing").entries.map { it.text } == listOf("Hat", "Sunscreen") }

    compose.onNodeWithContentDescription("More for Hat").performClick()
    compose.onNodeWithText(Lists.DELETE).performClick()
    waitFor("Deleted Hat")
    compose.waitUntil(5_000) { list("Packing").entries.size == 1 }

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { list("Packing").entries.map { it.text } == listOf("Hat", "Sunscreen") }
  }

  @Test
  fun an_entry_checked_off_while_another_is_held_moves_to_checked() {
    runBlocking { lists.addToList("Packing", listOf("Sunscreen", "Hat", "Towel")) }
    showList("Packing")
    val entries = list("Packing").entries
    val held = entries.first { it.text == "Sunscreen" }
    val hat = entries.first { it.text == "Hat" }

    // Sunscreen is picked up and stays held.
    compose.onNodeWithTag(ListsTags.entry(held.id)).performTouchInput {
      down(center)
      moveBy(Offset(0f, 1f), delayMillis = viewConfiguration.longPressTimeoutMillis + 200)
      moveBy(Offset(0f, 2f))
    }
    compose.waitForIdle()
    // Hat is checked off meanwhile, as sync or a second finger would, and sits between two open ones in the held order.
    runBlocking { lists.setDone(hat, true) }
    waitForBox(hat.id, on = true)
    compose.onNodeWithTag(ListsTags.entry(held.id)).performTouchInput { up() }

    compose.waitForIdle()
    compose.onNodeWithText(ListsWords.LEFT).assertExists()
    compose.onNodeWithText(ListsWords.CHECKED).assertExists()
  }

  @Test
  fun a_tap_on_the_words_changes_them() {
    runBlocking { lists.addToList("Packing", listOf("Sunscren")) }
    showList("Packing")

    compose.onNodeWithText("Sunscren").performClick()
    compose.onNode(androidx.compose.ui.test.isFocused()).run {
      performTextReplacement("Sunscreen")
      performImeAction()
    }

    compose.waitUntil(5_000) { list("Packing").entries.single().text == "Sunscreen" }
  }

  @Test
  fun rename_says_a_name_is_taken_then_renames_with_undo() {
    runBlocking {
      lists.createList("Packing")
      lists.createList("Errands")
    }
    showList("Packing")

    compose.onNodeWithTag(ListsTags.LIST_OPTIONS).performClick()
    compose.onNodeWithText(Lists.RENAME).performClick()
    compose.onNodeWithTag(ListsTags.NAME_FIELD).performTextReplacement("Errands")
    compose.onAllNodesWithText(Lists.RENAME).fetchSemanticsNodes().let { assertTrue(it.size >= 2) }
    compose.onNode(androidx.compose.ui.test.hasText(Lists.RENAME) and androidx.compose.ui.test.hasClickAction()).performClick()
    waitFor("The name Errands is already used.")

    compose.onNodeWithTag(ListsTags.NAME_FIELD).performTextReplacement("Trip")
    compose.onNode(androidx.compose.ui.test.hasText(Lists.RENAME) and androidx.compose.ui.test.hasClickAction()).performClick()
    waitFor("Renamed to Trip")
    compose.onNodeWithTag(io.github.dl4p1n.waypoint.ui.common.PageTags.TITLE).assertExists()

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { runBlocking { lists.observeOverview().first().any { it.name == "Packing" } } }
  }

  @Test
  fun delete_list_closes_it_and_says_so_with_undo() {
    runBlocking { lists.addToList("Packing", listOf("Sunscreen")) }
    var closed = false
    showList("Packing", onClose = { closed = true })

    compose.onNodeWithTag(ListsTags.LIST_OPTIONS).performClick()
    compose.onNodeWithText(Lists.DELETE_LIST).performClick()

    compose.waitUntil(5_000) { closed }
    // The list closes as soon as it's gone, which can be a moment before its message is said.
    compose.waitUntil(5_000) { viewModel.message.value?.text == "Removed Packing" }

    viewModel.undo(viewModel.message.value!!)
    compose.waitUntil(5_000) { runBlocking { lists.observeOverview().first().any { it.name == "Packing" && it.entries.size == 1 } } }
  }
}
