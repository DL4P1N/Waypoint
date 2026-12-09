package io.github.dl4p1n.waypoint.capture

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.CaptureBar
import io.github.dl4p1n.waypoint.ui.todo.TodoTags
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Share to Waypoint and the Quick Settings tile put a line in To do's capture box, ready to send. */
@RunWith(AndroidJUnit4::class)
class CaptureTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun a_share_carries_its_text_and_the_tile_opens_the_box_empty() {
    val shared = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.invalid/a").putExtra(Intent.EXTRA_SUBJECT, "Made-up article")
    assertEquals("Made-up article https://example.invalid/a", CaptureActivity.read(shared))
    assertEquals("", CaptureActivity.read(Intent(CaptureActivity.ACTION_CAPTURE)))
    assertNull(CaptureActivity.read(Intent(Intent.ACTION_SEND).setType("image/png")))
    assertNull(CaptureActivity.read(Intent(Intent.ACTION_VIEW)))
  }

  @Test
  fun a_draft_goes_in_the_box_with_focus_and_sends_like_typing() {
    val drafts = MutableStateFlow<String?>(null)
    val added = mutableListOf<String>()
    compose.setContent { WaypointTheme { CaptureBar(onAdd = { added += it; true }, drafts = drafts) } }

    drafts.value = "Return the made-up library book tomorrow"
    compose.waitUntil(5_000) { drafts.value == null }
    compose.onNodeWithTag(TodoTags.CAPTURE).assertTextEquals("Return the made-up library book tomorrow")
    compose.onNodeWithTag(TodoTags.CAPTURE).assertIsFocused()

    compose.onNodeWithTag(TodoTags.CAPTURE_SEND).performClick()
    assertEquals(listOf("Return the made-up library book tomorrow"), added)
    compose.onNodeWithTag(TodoTags.CAPTURE).assertTextEquals(TodoPageWords.CAPTURE_HINT, "")
  }
}
