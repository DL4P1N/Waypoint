package io.github.dl4p1n.waypoint.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.home.HomeTags
import io.github.dl4p1n.waypoint.ui.todo.TodoTags
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole app recreated, as when the phone turns, dark mode comes on or the window is split. It only looks: nothing
 * on the phone is changed but the time Pair with your PC was last opened.
 */
@RunWith(AndroidJUnit4::class)
class TurningThePhoneTest {
  @get:Rule val compose = createEmptyComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size

  @Test
  fun turning_the_phone_keeps_what_to_do_was_showing() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      compose.waitUntil(10_000) { count(hasTestTag(HomeTags.LIST)) > 0 }
      compose.onNodeWithTag(NavTags.tab(Tab.Todo)).performClick()
      compose.waitUntil(5_000) { count(hasTestTag(TodoTags.SEARCH)) > 0 }
      compose.onNodeWithTag(TodoTags.SEARCH).performTextInput("made up words")
      compose.waitForIdle()

      scenario.recreate()

      // To do's search is kept by its ViewModel, which outlives the activity.
      compose.waitUntil(5_000) { count(hasTestTag(TodoTags.SEARCH) and typed("made up words")) == 1 }
    }
  }

  @Test
  fun a_pairing_link_is_taken_once_and_not_again_when_the_phone_turns() {
    // A link is only taken within 10 minutes of opening Pair with your PC.
    WaypointApp.of(context).syncIdentity.openedPairing(System.currentTimeMillis())
    val link = Intent(Intent.ACTION_VIEW, Uri.parse("waypoint://pair?made-up")).setClass(context, MainActivity::class.java)
    ActivityScenario.launch<MainActivity>(link).use { scenario ->
      compose.waitUntil(10_000) { count(pairScreen) == 1 }
      Espresso.pressBack()
      compose.waitUntil(5_000) { count(hasTestTag(HomeTags.LIST)) > 0 }

      scenario.recreate()

      compose.waitUntil(10_000) { count(hasTestTag(HomeTags.LIST)) > 0 }
      compose.waitForIdle()
      compose.onNode(pairScreen).assertDoesNotExist()
    }
  }

  private val pairScreen = hasTestTag(PageTags.TITLE) and hasText(SyncWords.SECTION)

  private fun typed(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))
}
