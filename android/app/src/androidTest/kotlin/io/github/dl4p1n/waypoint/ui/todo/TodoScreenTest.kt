package io.github.dl4p1n.waypoint.ui.todo

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.SetupCard
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.DatabaseIdling
import androidx.compose.ui.state.ToggleableState
import io.github.dl4p1n.waypoint.data.toItem
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onAllNodesWithTag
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
  private lateinit var filters: FilterRepository

  private class MemoryPrefs : ListPrefs {
    override var hideDone = false
    override var filterId: Long? = null
    override var setupCard: String? = SetupCard.DONE
  }

  private val prefs = MemoryPrefs()

  @Before
  fun open() {
    // The rule waits for the database's queries, so the screen has what they read before it's looked at.
    db = DatabaseIdling.inMemory(ApplicationProvider.getApplicationContext(), compose)
    val now = Now { today.atTime(10, 0) }
    repo = TodoRepository(db, now)
    filters = FilterRepository(db, now)
  }

  // The in-memory database isn't closed here: the screen and its ViewModel outlive @After until the rule tears the
  // activity down, and closing it under them fails their last reads. It goes away with the test.

  /** Shows To do, once it has read the list. */
  private fun show(withFilters: Boolean = false): TodoViewModel {
    val viewModel = TodoViewModel(repo, prefs, MessageBus(), filters.takeIf { withFilters })
    compose.setContent { WaypointTheme { TodoRoute(viewModel, onOpen = {}, bottomBar = { CaptureBar(onAdd = viewModel::capture) }) } }
    compose.waitUntil(5_000) { viewModel.state.value.loaded }
    compose.waitForIdle()
    return viewModel
  }

  /** Waits for [text] to show, as it does a moment after a change is saved. */
  private fun waitFor(text: String) = compose.waitUntil(5_000) { count(text) >= 1 }

  /** Waits for a row's box to show ticked, or not. */
  private fun waitForBox(id: Long, on: Boolean) =
    compose.waitUntil(5_000) {
      compose.onAllNodes(androidx.compose.ui.test.hasTestTag(TodoTags.checkbox(id)) and SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, if (on) ToggleableState.On else ToggleableState.Off))
        .fetchSemanticsNodes().isNotEmpty()
    }

  private fun add(item: Item) = runBlocking { repo.add(item) }

  private fun find(id: Long) = runBlocking { repo.find(id)!! }

  /**
   * Presses the box's Add button through its click action, not a tap at its spot on screen: typing opens the soft
   * keyboard, and the box slides up above it, so a tap aimed while it moves can land where the button was.
   */
  private fun pressSend() {
    compose.waitForIdle()
    compose.onNodeWithTag(TodoTags.CAPTURE_SEND).performSemanticsAction(SemanticsActions.OnClick)
  }

  private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

  @Test
  fun the_page_is_up_next_under_todays_date() {
    show()

    compose.waitUntil(5_000) { compose.onAllNodesWithTag(TodoTags.TOP_DATE).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")
    compose.onNodeWithTag(TodoTags.TOP_DATE).assertTextEquals("Monday, November 2")
  }

  @Test
  fun an_empty_list_says_where_to_start() {
    show()

    compose.waitUntil(5_000) { count("Nothing on To do yet. Type anything in the box below, or press +.") == 1 }
  }

  @Test
  fun the_checkbox_finishes_an_item_and_undo_brings_it_back() {
    val item = add(Item(0, ItemKind.Task, "Made up errand", today))
    show()

    compose.onNodeWithText("Today").assertExists()
    compose.onNodeWithText("Hide done").assertExists()
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertIsOff().performClick()

    compose.waitUntil(5_000) { find(item.id).done }
    waitForBox(item.id, on = true)
    waitFor("Marked Made up errand done")
    waitFor("Hide 1 done")

    compose.onNodeWithText("Undo").performClick()

    compose.waitUntil(5_000) { !find(item.id).done }
    waitForBox(item.id, on = false)
    compose.onNodeWithTag(UndoBarTags.BAR).assertDoesNotExist()
  }

  @Test
  fun the_bar_stays_until_closed() {
    val item = add(Item(0, ItemKind.Task, "Made up errand", today))
    show()

    compose.onNodeWithTag(TodoTags.checkbox(item.id)).performClick()
    compose.waitUntil(5_000) { count("Marked Made up errand done") == 1 }
    compose.mainClock.advanceTimeBy(30_000)
    compose.onNodeWithText("Marked Made up errand done").assertExists()

    compose.onNodeWithTag(UndoBarTags.CLOSE).performClick()

    compose.onNodeWithTag(UndoBarTags.BAR).assertDoesNotExist()
    assertTrue(find(item.id).done)
  }

  @Test
  fun each_day_shows_scheduled_then_to_do_with_the_kind_in_the_detail() {
    add(Item(0, ItemKind.Task, "Made up errand", today))
    add(Item(0, ItemKind.Event, "Made up dentist", today, LocalTime.of(14, 0), LocalTime.of(15, 0)))
    show()

    compose.onNodeWithText("Scheduled").assertExists()
    // The sub-heading inside the day's panel, not the top bar's page name.
    compose.onNode(hasText("To do") and androidx.compose.ui.test.isHeading() and !androidx.compose.ui.test.hasTestTag(io.github.dl4p1n.waypoint.ui.common.PageTags.TITLE)).assertExists()
    // The start time sits at the row's end; the detail line says the kind and when it ends.
    compose.onNodeWithText("Event  ·  until 3:00 PM").assertExists()
    compose.onNodeWithText("2:00 PM").assertExists()
  }

  @Test
  fun only_the_next_open_step_shows_with_how_many_more() {
    val essay = add(Item(0, ItemKind.Deadline, "Made up essay", today))
    for (step in listOf("Outline", "Draft", "Edit", "Hand in")) add(Item(0, ItemKind.Task, step, parentItemId = essay.id))
    show()

    compose.onNodeWithText("Outline").assertExists()
    compose.onNodeWithText("Draft").assertDoesNotExist()
    compose.onNodeWithText("3 more after this").assertExists()
  }

  @Test
  fun tapping_the_words_picks_the_row_and_shows_its_full_text_and_a_second_tap_lets_go() {
    val item = add(Item(0, ItemKind.Task, "Made up landlord…", today, body = "Made up landlord, about the sink that drips."))
    show()

    compose.onNodeWithText("Made up landlord, about the sink that drips.").assertDoesNotExist()
    compose.onNodeWithTag(TodoTags.row(item.id)).performClick()

    compose.onNodeWithTag(TodoTags.row(item.id)).assertIsSelected()
    compose.onNodeWithText("Made up landlord, about the sink that drips.").assertExists()
    assertFalse(find(item.id).done)

    compose.onNodeWithTag(TodoTags.row(item.id)).performClick()
    compose.onNodeWithText("Made up landlord, about the sink that drips.").assertDoesNotExist()
  }

  @Test
  fun show_full_text_from_the_menu_keeps_it_open() {
    val item = add(Item(0, ItemKind.Task, "Made up landlord…", today, body = "The whole made up text."))
    show()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Show full text").performClick()
    compose.onNodeWithText("The whole made up text.").assertExists()

    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Hide full text").performClick()
    compose.onNodeWithText("The whole made up text.").assertDoesNotExist()
  }

  @Test
  fun long_press_picks_several_and_their_menu_marks_them_all_done_with_one_undo() {
    val a = add(Item(0, ItemKind.Task, "Made up errand", today))
    val b = add(Item(0, ItemKind.Task, "Made up chore", today))
    add(Item(0, ItemKind.Task, "Made up other", today))
    show()

    compose.onNodeWithTag(TodoTags.row(a.id)).performTouchInput { longClick() }
    compose.onNodeWithText("1 selected").assertExists()
    compose.onNodeWithTag(TodoTags.row(b.id)).performClick()
    compose.onNodeWithText("2 selected").assertExists()

    compose.onNodeWithTag(TodoTags.menu(a.id)).performClick()
    compose.onNodeWithText("Reschedule 2").assertExists()
    compose.onNodeWithText("Delete 2").assertExists()
    compose.onNodeWithText("Clear selection").assertExists()
    compose.onNodeWithText("Mark 2 done").performClick()

    compose.waitUntil(5_000) { find(a.id).done && find(b.id).done }
    waitFor("Marked 2 done.")
    compose.onNodeWithTag(TodoTags.SELECTION_BAR).assertDoesNotExist()

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { !find(a.id).done && !find(b.id).done }
  }

  @Test
  fun several_rows_move_together_and_clear_selection_lets_go() {
    val a = add(Item(0, ItemKind.Task, "Made up errand", today))
    val b = add(Item(0, ItemKind.Task, "Made up chore", today))
    show()

    compose.onNodeWithTag(TodoTags.row(a.id)).performTouchInput { longClick() }
    compose.onNodeWithTag(TodoTags.row(b.id)).performTouchInput { longClick() }
    compose.onNodeWithTag(TodoTags.SELECTION_MENU).performClick()
    compose.onNodeWithText("Reschedule 2").performClick()
    compose.onNodeWithText("Tomorrow").performClick()

    compose.waitUntil(5_000) { find(a.id).dueDate == today.plusDays(1) && find(b.id).dueDate == today.plusDays(1) }
    waitFor("Moved 2 to Tuesday, Nov 3.")

    compose.onNodeWithTag(TodoTags.row(a.id)).performTouchInput { longClick() }
    compose.onNodeWithTag(TodoTags.SELECTION_MENU).performClick()
    compose.onNodeWithText("Clear selection").performClick()
    compose.onNodeWithTag(TodoTags.SELECTION_BAR).assertDoesNotExist()
  }

  @Test
  fun search_to_do_keeps_only_matching_rows() {
    add(Item(0, ItemKind.Task, "Made up errand", today))
    add(Item(0, ItemKind.Task, "Buy made up stamps", today))
    show()

    compose.onNodeWithTag(TodoTags.SEARCH).performTextInput("stamps")

    compose.waitUntil(5_000) { count("Made up errand") == 0 }
    compose.onNodeWithText("Buy made up stamps").assertExists()

    compose.onNodeWithTag(TodoTags.SEARCH).performTextInput(" nothing")
    compose.waitUntil(5_000) { count("Nothing matches that search.") == 1 }
  }

  @Test
  fun a_new_filter_opens_and_rows_move_into_it() {
    val item = add(Item(0, ItemKind.Task, "Made up report", today))
    show(withFilters = true)

    compose.waitUntil(5_000) { count("Personal  ·  1") == 1 }
    compose.onNodeWithTag(TodoTags.NEW_FILTER).performClick()
    compose.onNodeWithTag(TodoTags.DIALOG_FIELD).performTextInput("personal")
    compose.onNode(hasText("Add") and hasClickAction() and !androidx.compose.ui.test.hasTestTag(TodoTags.CAPTURE_SEND)).performClick()
    compose.onNodeWithText("The name personal is already used.").assertExists()
    compose.onNodeWithTag(TodoTags.DIALOG_FIELD).performTextInput(" stuff")
    compose.onNode(hasText("Add") and hasClickAction() and !androidx.compose.ui.test.hasTestTag(TodoTags.CAPTURE_SEND)).performClick()

    compose.waitUntil(5_000) { count("Nothing for personal stuff.") == 1 }
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("personal stuff")

    compose.onNodeWithTag(TodoTags.filter("all")).performClick()
    compose.onNodeWithTag(TodoTags.menu(item.id)).performClick()
    compose.onNodeWithText("Move to filter").performClick()
    compose.onNode(hasText("personal stuff") and hasAnyAncestor(isPopup())).performClick()

    compose.waitUntil(5_000) { find(item.id).filterId != null }
    compose.waitUntil(5_000) { count("Moved Made up report to personal stuff") == 1 }
    compose.waitUntil(5_000) { count("personal stuff  ·  1") == 1 }
  }

  @Test
  fun remove_filter_puts_its_rows_under_personal_and_undo_brings_it_back() {
    val work = runBlocking {
      filters.ensurePersonal()
      filters.create("Made up work").filter!!
    }
    add(Item(0, ItemKind.Task, "Made up report", today, filterId = work.id))
    show(withFilters = true)

    compose.waitUntil(5_000) { count("Made up work  ·  1") == 1 }
    compose.onNodeWithTag(TodoTags.filter(work.id.toString())).performTouchInput { longClick() }
    compose.onNodeWithText("Remove filter").performClick()

    compose.waitUntil(5_000) { count("Removed Made up work. Its items are under Personal now.") == 1 }
    compose.waitUntil(5_000) { count("Personal  ·  1") == 1 }

    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { count("Made up work  ·  1") == 1 }
  }

  @Test
  fun the_setup_card_shows_on_a_fresh_copy_until_hidden() {
    prefs.setupCard = null
    show()

    compose.waitUntil(5_000) { count(SetupCard.TITLE) == 1 }
    compose.onNodeWithText("Add your first task with +, or type anything in the box below").assertExists()
    compose.onNodeWithText("Nothing on To do yet.").assertExists()

    compose.onNodeWithText("Hide this").performClick()

    compose.onNodeWithTag(TodoTags.SETUP_CARD).assertDoesNotExist()
    assertEquals(SetupCard.DONE, prefs.setupCard)
  }

  @Test
  fun quick_capture_adds_a_reminder_for_tomorrow_and_says_so() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("call the made up dentist tomorrow 3pm")
    pressSend()

    compose.waitUntil(5_000) { count("Call the made up dentist") == 1 }
    compose.onNodeWithText("Tomorrow").assertExists()
    compose.onNodeWithText("Reminder").assertExists()
    compose.onNodeWithText("3:00 PM").assertExists()
    waitFor("Added Call the made up dentist to To do, for Tue, Nov 3 at 3:00 PM")
    compose.onNodeWithTag(TodoTags.CAPTURE).assert(typed(""))
    val added = runBlocking { db.items().find(1)!!.toItem() }
    assertEquals(ItemKind.Reminder, added.kind)
    assertEquals(today.plusDays(1), added.dueDate)
  }

  @Test
  fun quick_capture_keeps_a_line_it_cannot_read_and_says_how_to_write_it() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("party 13/45")
    pressSend()

    compose.onNodeWithText("Try a day like today, tomorrow, friday, 11/14, or 2026-11-14.").assertExists()
    compose.onNodeWithTag(TodoTags.CAPTURE).assert(typed("party 13/45"))
  }

  @Test
  fun undo_after_quick_capture_takes_it_back_off() {
    show()

    compose.onNodeWithTag(TodoTags.CAPTURE).performTextInput("buy stamps")
    pressSend()
    compose.waitUntil(5_000) { count("Buy stamps") == 1 }
    waitFor("Added Buy stamps to To do, with no date")

    compose.onNodeWithText("Undo").performClick()

    compose.waitUntil(5_000) { count("Buy stamps") == 0 }
  }

  @Test
  fun hide_done_takes_done_rows_off_the_list() {
    val item = add(Item(0, ItemKind.Task, "Made up errand", today)).also { runBlocking { repo.finish(it.id) } }
    show()

    compose.onNodeWithText("Made up errand").assertExists()
    compose.onNodeWithText("Hide 1 done").performClick()

    compose.waitUntil(5_000) { count("Made up errand") == 0 }
    assertTrue(prefs.hideDone)
    compose.onNodeWithTag(TodoTags.checkbox(item.id)).assertDoesNotExist()
    assertNull(prefs.filterId)
  }

  /** What's typed in a box, leaving out its placeholder. */
  private fun typed(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))
}
