package io.github.dl4p1n.waypoint.ui.session

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.dl4p1n.waypoint.ui.home.HomeTags
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Back from the session card when a notification opened it with Waypoint closed: the app's first page, not the
 * phone's home screen. It only looks: nothing on the phone is changed.
 */
@RunWith(AndroidJUnit4::class)
class SessionBackTest {
  @get:Rule val compose = createEmptyComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size

  /** As the "Two minutes are up" notification opens it: on its own, with nothing of Waypoint's under it. */
  private fun openedByANotification(): ActivityScenario<SessionActivity> =
    ActivityScenario.launch(SessionActivity.openIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))

  /** The page Back opened stays up when the card closes, so it's closed here. */
  @After
  fun closeWhatBackOpened() {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      Stage.values().flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.forEach { it.finish() }
    }
  }

  @Test
  fun the_phones_back_opens_the_apps_first_page() {
    openedByANotification().use {
      compose.waitUntil(10_000) { count(hasContentDescription("Back")) == 1 }

      // Leaving for the phone's home screen, as it did, fails here: Espresso says no activity is left.
      Espresso.pressBack()

      compose.waitUntil(10_000) { count(hasTestTag(HomeTags.LIST)) > 0 }
    }
  }

  @Test
  fun the_cards_back_arrow_opens_the_apps_first_page() {
    openedByANotification().use {
      compose.waitUntil(10_000) { count(hasContentDescription("Back")) == 1 }

      compose.onNodeWithContentDescription("Back").performClick()

      compose.waitUntil(10_000) { count(hasTestTag(HomeTags.LIST)) > 0 }
    }
  }
}
