package io.github.dl4p1n.waypoint.ui.find

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.find.FindAnywhere
import io.github.dl4p1n.waypoint.core.find.FoundPage
import io.github.dl4p1n.waypoint.core.find.FoundTarget
import io.github.dl4p1n.waypoint.core.find.FoundThing
import io.github.dl4p1n.waypoint.data.FindRepository
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Find anywhere on a database in memory: one box, results grouped by page, and a tap opens the thing. */
@RunWith(AndroidJUnit4::class)
class FindScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 12, 8)
  private var now: LocalDateTime = today.atTime(9, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository
  private val opened = mutableListOf<FoundThing>()

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    todo = TodoRepository(db, Now { now })
    val lists = ListsRepository(db, todo, Now { now })
    runBlocking {
      todo.add(Item(0, ItemKind.Deadline, "Made-up essay draft", today.plusDays(2)))
      val done = todo.add(Item(0, ItemKind.Task, "Return the made-up essay book", today))
      todo.finish(done.id)
      lists.createList("Packing")
      lists.addEntry("Packing", "Essay folder")
      NotesRepository(db, Now { now }).create("Essay ideas", "A made-up outline", null)
    }
    val viewModel = FindViewModel(FindRepository(db, lists)::read, hasBudget = false)
    compose.setContent { WaypointTheme { FindRoute(viewModel, onOpen = { opened += it }) } }
  }

  private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

  @Test
  fun one_search_finds_things_on_every_page_grouped_by_page() {
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals(FindAnywhere.TITLE)
    compose.onNodeWithTag(FindTags.HINT).assertTextEquals(FindAnywhere.startHint(hasBudget = false))

    compose.onNodeWithTag(FindTags.BOX).performTextInput("essay")
    waitFor("4 found")

    compose.onNodeWithText("Made-up essay draft").assertExists()
    compose.onNodeWithText("Dec 10").assertExists()
    compose.onNodeWithText("Packing list").assertExists()
    compose.onNodeWithText("Essay ideas").assertExists()
    compose.onNodeWithText("finished Dec 8").assertExists()
    listOf("To do", "Lists", "Notes", "History").forEach { compose.onNodeWithText(it).assertExists() }
  }

  @Test
  fun a_tap_opens_the_thing_and_the_search_key_opens_the_first() {
    compose.onNodeWithTag(FindTags.BOX).performTextInput("ideas")
    waitFor("1 found")
    compose.onNodeWithTag(FindTags.result(0)).performClick()
    assertEquals(FoundPage.Notes, opened.single().page)
    assertEquals(FoundTarget.Note::class, opened.single().target::class)

    compose.onNodeWithTag(FindTags.BOX).performTextReplacement("draft")
    compose.onNodeWithTag(FindTags.BOX).performImeAction()
    compose.waitUntil(5_000) { opened.size == 2 }
    assertEquals("Made-up essay draft", opened.last().title)
  }

  @Test
  fun nothing_found_says_so_with_the_words() {
    compose.onNodeWithTag(FindTags.BOX).performTextInput("zebra")
    waitFor("Nothing on any page matches \"zebra\".")
  }
}
