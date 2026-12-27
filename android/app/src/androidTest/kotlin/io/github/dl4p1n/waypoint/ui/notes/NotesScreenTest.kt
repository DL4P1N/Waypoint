package io.github.dl4p1n.waypoint.ui.notes

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Notes page, a list of notes, and the note editor, each on its own with an in-memory database. */
@RunWith(AndroidJUnit4::class)
class NotesScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private lateinit var db: WaypointDatabase
  private lateinit var repo: NotesRepository
  private val bus = NotesBus()

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = NotesRepository(db, Now { LocalDateTime.of(2026, 12, 8, 10, 0) })
  }

  // The database isn't closed in @After: the screens' ViewModels still read it until the rule tears the activity down.

  private fun note(title: String, body: String, folder: Long? = null) = runBlocking { repo.create(title, body, folder) }

  private fun body(id: Long) = runBlocking { repo.find(id)?.body }

  @Test
  fun the_notes_page_lists_all_unfiled_the_folders_and_saved_spots() {
    val folder = runBlocking { repo.createFolder("Made up class", null).id }
    note("Lecture 1", "Cells", folder)
    note("Soup to try", "Lentils")
    compose.setContent { WaypointTheme { NotesPlaces(NotesViewModel(repo, bus)) } }

    compose.onNodeWithText("All notes").assertIsDisplayed()
    compose.onNodeWithText("Unfiled").assertIsDisplayed()
    compose.onNodeWithText("Made up class").assertIsDisplayed()
    compose.onNodeWithTag(NotesTags.UNFILED).assert(hasText("1", substring = true))
    compose.onNodeWithText("Saved spots").assertIsDisplayed()
    compose.onNodeWithText("From Save my spot").assertIsDisplayed()
  }

  @Test
  fun a_new_folder_is_named_from_the_add_menu() {
    compose.setContent { WaypointTheme { NotesPlaces(NotesViewModel(repo, bus)) } }

    compose.onNodeWithTag(NotesTags.ADD).performClick()
    compose.onNodeWithText("Folder").performClick()
    compose.onNodeWithText("New folder").assertIsDisplayed()
    compose.onNodeWithTag(NoteDialogTags.NAME).performTextInput("Made up club")
    compose.onNodeWithText("Add").performClick()

    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Made up club")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(listOf("Made up club"), runBlocking { repo.observeFolders().first().map { it.folder.name } })
  }

  @Test
  fun search_finds_notes_by_their_words_and_says_when_nothing_matches() {
    note("Hike packing ideas", "Water, two bottles")
    note("Soup to try", "Lentils and cumin")
    compose.setContent { WaypointTheme { NoteListScreen(NotesViewModel(repo, bus), Place.All) } }

    compose.onNodeWithText("All notes").assertIsDisplayed()
    compose.onNodeWithText("Hike packing ideas").assertIsDisplayed()
    compose.onNodeWithText("Water, two bottles").assertIsDisplayed()
    compose.onAllNodes(hasText("Dec 8", substring = true)).onFirst().assertIsDisplayed()

    compose.onNodeWithTag(NotesTags.SEARCH).performTextInput("cumin")
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Hike packing ideas")).fetchSemanticsNodes().isEmpty() }
    compose.onNodeWithText("Soup to try").assertIsDisplayed()

    compose.onNodeWithTag(NotesTags.SEARCH).performTextClearance()
    compose.onNodeWithTag(NotesTags.SEARCH).performTextInput("nothing like this")
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("No notes match that search.")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun delete_note_says_so_and_undo_brings_it_back() {
    val id = note("Hike packing ideas", "Water")
    compose.setContent { WaypointTheme { NoteListScreen(NotesViewModel(repo, bus), Place.All) } }

    compose.onNodeWithContentDescription("More for Hike packing ideas").performClick()
    compose.onNodeWithText("Delete note").performClick()

    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Deleted Hike packing ideas")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(null, body(id))
    compose.onNodeWithText("Undo").performClick()
    compose.waitUntil(5_000) { body(id) == "Water" }
    compose.onNodeWithText("Hike packing ideas").assertIsDisplayed()
  }

  private fun editor(id: Long = 0) =
    NoteEditorViewModel(repo, bus, id, null, CoroutineScope(SupervisorJob() + Dispatchers.Main), pause = 50).also { viewModel ->
      compose.setContent { WaypointTheme { NoteEditorRoute(viewModel, onClose = {}) } }
    }

  @Test
  fun a_new_note_is_saved_once_something_is_typed() {
    val viewModel = editor()

    compose.onNodeWithTag(NoteEditorScreenTags.TITLE).performTextInput("Made up plan")
    compose.waitUntil(5_000) { viewModel.id != 0L }
    compose.onNodeWithTag(NoteEditorTags.line(0)).performClick()
    compose.onNodeWithTag(NoteEditorTags.line(0)).performTextInput("Buy stamps")

    compose.waitUntil(5_000) { body(viewModel.id) == "Buy stamps" }
    assertEquals("Made up plan", runBlocking { repo.find(viewModel.id)!!.title })
    compose.waitUntil(5_000) { compose.onAllNodes(hasText("Saved")).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun the_toolbar_makes_a_line_a_checklist_item() {
    val id = note("Made up list", "Charge the phone")
    val viewModel = editor(id)

    compose.onNodeWithTag(NoteEditorTags.line(0)).performClick()
    compose.onNodeWithTag(NoteEditorTags.line(0)).assertIsFocused()
    // Pressed through its action, not a tap at a spot: the keyboard can still be sliding the toolbar up.
    compose.onNodeWithTag(NoteToolbarTags.tool("Checklist")).performSemanticsAction(SemanticsActions.OnClick)

    compose.waitUntil(5_000) { viewModel.editor!!.markdown == "- [ ] Charge the phone" }
    compose.waitUntil(5_000) { body(id) == "- [ ] Charge the phone" }
  }

  @Test
  fun show_markdown_shows_the_marks_and_keeps_the_note_as_it_was() {
    val id = note("Made up", "Some **bold** words")
    val viewModel = editor(id)

    compose.onNodeWithText("Show Markdown").performClick()
    compose.onNodeWithText("Show formatted").assertIsDisplayed()
    compose.onNodeWithTag(NoteEditorTags.line(0)).assert(hasText("Some **bold** words", substring = true))
    assertEquals("Some **bold** words", viewModel.editor!!.markdown)

    compose.onNodeWithText("Show formatted").performClick()
    compose.onNodeWithText("Show Markdown").assertIsDisplayed()
    assertEquals("Some **bold** words", body(id))
  }

  @Test
  fun a_deleted_note_stays_deleted_when_its_editor_closes() {
    val id = note("Made up errands", "Stamps")
    val store = ViewModelStore()
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          NoteEditorViewModel(repo, bus, id, null, CoroutineScope(SupervisorJob() + Dispatchers.Main), pause = 50) as T
      }
    lateinit var viewModel: NoteEditorViewModel
    InstrumentationRegistry.getInstrumentation().runOnMainSync { viewModel = ViewModelProvider(store, factory)[NoteEditorViewModel::class.java] }
    compose.waitUntil(5_000) { viewModel.editor != null }

    var closed = false
    InstrumentationRegistry.getInstrumentation().runOnMainSync { viewModel.delete { closed = true } }
    compose.waitUntil(5_000) { closed }
    InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
    compose.waitForIdle()
    Thread.sleep(300)

    assertEquals(emptyList<String>(), runBlocking { repo.observeRows().first().map { it.title } })
  }
}
