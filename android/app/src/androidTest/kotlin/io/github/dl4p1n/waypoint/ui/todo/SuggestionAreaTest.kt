package io.github.dl4p1n.waypoint.ui.todo

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.suggest.SuggestionCard
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.data.suggest.SuggestionMemory
import io.github.dl4p1n.waypoint.data.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The suggestion card and the buttons under it on To do, on a database in memory. */
@RunWith(AndroidJUnit4::class)
class SuggestionAreaTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate.of(2026, 11, 9)
  private var now: LocalDateTime = today.atTime(10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository
  private lateinit var store: SuggestionStore
  private val bus = MessageBus()
  private val started = mutableListOf<Pair<Long, String>>()
  private var going: Session? = null
  private var opened = 0

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    todo = TodoRepository(db, Now { now })
    store = SuggestionStore(db.suggestion(), SuggestionMemory.InMemory())
  }

  private fun add(title: String, kind: ItemKind = ItemKind.Task, inDays: Long? = 0) = runBlocking { todo.add(Item(0, kind, title, inDays?.let { today.plusDays(it) })) }

  private fun show() {
    val viewModel = SuggestionViewModel(todo, store, bus, session = { going })
    compose.setContent { WaypointTheme { SuggestionArea(viewModel, { id, method -> started += id to method }, onSaveSpot = { started += -1L to "spot" }, onOpenSession = { opened++ }) } }
  }

  private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

  private fun said(): String = runBlocking { withTimeout(5_000) { bus.messages.first().text } }

  @Test
  fun the_card_shows_the_pick_and_why_and_start_begins_on_it() {
    val paper = add("Made-up paper", ItemKind.Deadline, 1)
    show()

    waitFor("Made-up paper")
    compose.onNodeWithText("Due tomorrow").assertIsDisplayed()
    compose.onNodeWithTag(SuggestionTags.ROW_START).assertDoesNotExist()
    compose.onNodeWithTag(SuggestionTags.START).performClick()

    assertEquals(listOf(paper.id to SuggestionCard.SUGGESTED_METHOD), started)
  }

  @Test
  fun not_now_passes_it_on_for_today_and_the_next_one_shows() {
    add("Made-up paper", ItemKind.Deadline, 1)
    add("Email the made-up club", inDays = 3)
    show()

    waitFor("Made-up paper")
    compose.onNodeWithTag(SuggestionTags.NOT_NOW).performClick()
    waitFor("Email the made-up club")
    compose.onNodeWithText("Made-up paper").assertDoesNotExist()
    compose.onNodeWithText("Due Thursday").assertIsDisplayed()
  }

  @Test
  fun the_energy_buttons_start_one_small_thing_and_say_why() {
    add("Made-up paper", ItemKind.Deadline, 2)
    val email = add("Email the made-up club", inDays = 1)
    show()

    waitFor("I have 15 minutes")
    compose.onNodeWithTag(SuggestionTags.FIFTEEN).performClick()
    assertEquals("For 15 minutes: Email the made-up club. It's a small one. It's due tomorrow.", said())
    compose.waitUntil(5_000) { started.isNotEmpty() }
    assertEquals(email.id to SuggestionCard.ENERGY_METHOD, started.single())
  }

  @Test
  fun with_nothing_open_start_says_so_once_and_save_my_spot_opens_its_form() {
    show()

    waitFor("Save my spot")
    compose.onNodeWithTag(SuggestionTags.CARD).assertDoesNotExist()
    compose.onNodeWithTag(SuggestionTags.ROW_START).performClick()
    assertEquals(Activation.NOTHING_TO_PICK, said())
    compose.onNodeWithTag(SuggestionTags.SAVE_SPOT).performClick()
    assertEquals(listOf(-1L to "spot"), started)
  }

  @Test
  fun while_a_session_is_going_its_card_opens_it_again_and_the_suggestion_steps_aside() {
    val paper = add("Made-up paper", ItemKind.Deadline, 1)
    going = Session(1, paper.id, "Made-up paper", "Open the made-up outline", SessionStatus.Active, now, method = Activation.TODO_METHOD)
    show()

    waitFor("Low energy")
    compose.onNodeWithTag(SuggestionTags.CARD).assertDoesNotExist()
    compose.onNodeWithTag(SuggestionTags.ROW_START).assertDoesNotExist()
    compose.onNodeWithText("Open the made-up outline").assertIsDisplayed()
    compose.onNodeWithTag(SuggestionTags.OPEN_SESSION).performClick()
    compose.runOnIdle { assertEquals(1, opened) }
  }
}
