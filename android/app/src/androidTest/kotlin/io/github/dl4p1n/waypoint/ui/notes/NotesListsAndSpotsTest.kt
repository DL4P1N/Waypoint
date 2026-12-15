package io.github.dl4p1n.waypoint.ui.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.data.session.SessionRepository
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Notes page's Lists rows come from the Lists page, and Saved spots from Save my spot, as on the PC. */
@RunWith(AndroidJUnit4::class)
class NotesListsAndSpotsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val now = LocalDateTime.of(2026, 12, 8, 10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    todo = TodoRepository(db, Now { now })
  }

  // The database isn't closed in @After: the screens still read it until the rule tears the activity down.

  @Test
  fun the_notes_page_shows_the_lists_with_how_much_is_left_shopping_first() {
    val lists = ListsRepository(db, todo, Now { now })
    runBlocking {
      lists.addToList("Packing", listOf("Sunscreen", "Phone charger"))
      lists.addToList(Lists.SHOPPING, listOf("Oat milk", "Bananas", "Dish soap"))
      val packing = lists.observeOverview().first().first { it.name == "Packing" }
      lists.setDone(packing.entries.first(), true)
    }
    val source = ListSummaries.from(lists)
    assertEquals(listOf("Shopping  ·  3 left", "Packing  ·  1 left"), runBlocking { source.observe().first().map { it.label } })

    compose.setContent { WaypointTheme { NotesPlaces(NotesViewModel(NotesRepository(db, Now { now }), NotesBus(), source)) } }

    compose.onNodeWithText("Lists").assertIsDisplayed()
    compose.onNodeWithText("Shopping").assertIsDisplayed()
    compose.onNodeWithText("3 left", substring = true).assertIsDisplayed()
    compose.onNodeWithText("Packing").assertIsDisplayed()
    compose.onNodeWithText("1 left", substring = true).assertIsDisplayed()
  }

  @Test
  fun saved_spots_shows_what_save_my_spot_kept_newest_first() {
    val sessions = SessionRepository(db, Now { now }, todo)
    runBlocking {
      sessions.saveSpot(SpotForm("Made up essay", "page 2", "Write the topic sentence", "", ""))
      sessions.saveSpot(SpotForm("Made up lab report", "", "Graph the results", "", ""))
    }
    val source = SavedSpots.from(db.savedSpots())
    assertEquals(listOf("Made up lab report", "Made up essay"), runBlocking { source.observe().first().map { it.project } })

    compose.setContent { WaypointTheme { SavedSpotsScreen(source) } }

    compose.onNodeWithText("Made up essay").assertIsDisplayed()
    compose.onNodeWithText("Dec 8  ·  page 2").assertIsDisplayed()
    compose.onNodeWithText("Made up lab report").assertIsDisplayed()
    compose.onNodeWithText("Dec 8").assertIsDisplayed()
  }
}
