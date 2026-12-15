package io.github.dl4p1n.waypoint.ui.history

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.HistoryRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** History's rows, views, search, putting a row back, and Delete with Undo, on a database in memory. */
@RunWith(AndroidJUnit4::class)
class HistoryScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 12, 8)
  private var now: LocalDateTime = today.atTime(9, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private val prefs =
    object : HistoryPrefs {
      override var view: String? = null
    }

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { now })
  }

  private fun done(title: String, at: LocalDateTime): Item = runBlocking {
    now = at
    val item = repo.add(Item(0, ItemKind.Task, title, at.toLocalDate()))
    repo.finish(item.id)
    item
  }

  private fun show() {
    val viewModel = HistoryViewModel(HistoryRepository(db, repo), prefs)
    compose.setContent { WaypointTheme { HistoryRoute(viewModel) } }
  }

  private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

  private fun waitFor(text: String) = compose.waitUntil(5_000) { count(text) > 0 }

  @Test
  fun rows_show_newest_first_with_what_happened_and_when() {
    done("Take made up vitamins", today.minusDays(2).atTime(8, 0))
    done("Pay the made up phone bill", today.minusDays(1).atTime(18, 0))
    show()

    waitFor("Pay the made up phone bill")
    compose.onNodeWithText("Done Dec 7").assertExists()
    compose.onNodeWithText("Done Dec 6").assertExists()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("History")
    compose.onNodeWithTag(HistoryTags.filter(HistoryFilter.All)).assertIsSelected()
  }

  @Test
  fun unchecking_a_row_puts_it_back_on_to_do() {
    val item = done("Water the made up plants", today.atTime(8, 0))
    show()
    waitFor("Water the made up plants")

    compose.onNodeWithContentDescription("Put Water the made up plants back on the list").performClick()

    compose.waitUntil(5_000) { !runBlocking { repo.find(item.id)!!.done } }
    compose.waitUntil(5_000) { count("Water the made up plants") == 0 }
    compose.onNodeWithText("Nothing here yet. Things you finish or cancel show up here.").assertExists()

    // It's under Reopened now, not struck through, with no box.
    compose.onNodeWithTag(HistoryTags.filter(HistoryFilter.Reopened)).performClick()
    waitFor("Reopened Dec 8")
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Reopened")
    assertEquals(HistoryFilter.Reopened.name, prefs.view)
    assertEquals(0, compose.onAllNodes(hasText("Put Water the made up plants back on the list")).fetchSemanticsNodes().size)
  }

  @Test
  fun delete_takes_it_out_and_undo_brings_it_back() {
    val item = done("Sort made up photos", today.atTime(8, 0))
    show()
    waitFor("Sort made up photos")

    compose.onNodeWithContentDescription("More for Sort made up photos, Done Dec 8").performClick()
    compose.onNodeWithText("Delete").performClick()

    waitFor("Deleted Sort made up photos")
    compose.waitUntil(5_000) { count("Sort made up photos") == 0 }
    assertTrue(runBlocking { repo.find(item.id)!!.canceled })

    compose.onNodeWithText("Undo").performClick()
    waitFor("Sort made up photos")
    assertFalse(runBlocking { repo.find(item.id)!!.canceled })
  }

  @Test
  fun the_menu_reopens_too() {
    val item = done("Return made up library book", today.atTime(8, 0))
    show()
    waitFor("Return made up library book")

    compose.onNodeWithContentDescription("More for Return made up library book, Done Dec 8").performClick()
    compose.onNodeWithText("Copy title").assertExists()
    compose.onNodeWithText("Reopen").performClick()

    compose.waitUntil(5_000) { !runBlocking { repo.find(item.id)!!.done } }
  }

  @Test
  fun search_narrows_the_rows_and_says_when_nothing_matches() {
    done("Pay the made up phone bill", today.atTime(8, 0))
    done("Water the made up plants", today.atTime(9, 0))
    show()
    waitFor("Water the made up plants")

    compose.onNodeWithTag(HistoryTags.SEARCH).performTextInput("PHONE")
    compose.waitUntil(5_000) { count("Water the made up plants") == 0 }
    compose.onNodeWithText("Pay the made up phone bill").assertExists()

    compose.onNodeWithContentDescription("Clear search").performClick()
    compose.onNodeWithTag(HistoryTags.SEARCH).performTextInput("laundry")
    waitFor("Nothing in History matches \"laundry\". Open things are on To do.")
  }

  @Test
  fun each_view_says_what_shows_up_there_when_empty() {
    show()
    compose.onNodeWithTag(HistoryTags.filter(HistoryFilter.Past)).performClick()
    waitFor("Events that went by without being checked off show up here.")
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Past")
  }
}
