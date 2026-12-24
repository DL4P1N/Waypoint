package io.github.dl4p1n.waypoint.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.MoreItem
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.core.PickDate
import io.github.dl4p1n.waypoint.ui.common.PickDayDialog
import io.github.dl4p1n.waypoint.ui.common.PickDayTags
import io.github.dl4p1n.waypoint.ui.nav.MoreSheet
import io.github.dl4p1n.waypoint.ui.home.MoreUi
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A phone on its side, or half of a split screen: what doesn't fit scrolls, so the last buttons can be reached. */
@RunWith(AndroidJUnit4::class)
class ShortWindowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun a_day_can_be_picked_with_the_phone_on_its_side() {
    val scenario = compose.activityRule.scenario
    scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
    compose.waitUntil(10_000) {
      var turned = false
      scenario.onActivity { turned = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
      turned
    }
    val day = LocalDate.of(2026, 12, 8)
    var picked: LocalDate? = null
    compose.setContent { WaypointTheme { PickDayDialog("Made up errand", day, day, onPicked = { date, _ -> picked = date }, onDismiss = {}) } }

    compose.onNodeWithTag(PickDayTags.day(LocalDate.of(2026, 12, 31))).performScrollTo().performClick()
    compose.onNodeWithTag(PickDayTags.TIME).performScrollTo().assertIsDisplayed()
    compose.onNode(hasText(PickDate.MOVE) and hasClickAction() and hasAnyAncestor(hasTestTag(PickDayTags.GO))).performScrollTo().assertIsDisplayed().performClick()
    compose.waitForIdle()
    assertEquals(LocalDate.of(2026, 12, 31), picked)
  }

  @Test
  fun more_reaches_settings_when_there_is_little_height() {
    val picked = mutableListOf<MoreItem>()
    compose.setContent {
      WaypointTheme { Box(Modifier.height(280.dp), contentAlignment = Alignment.BottomCenter) { MoreSheet(MoreUi(), onPick = { picked += it }) } }
    }
    compose.onNodeWithTag(NavTags.more(MoreItem.History)).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(NavTags.more(MoreItem.Settings)).performScrollTo().assertIsDisplayed().performClick()
    compose.waitForIdle()
    assertEquals(listOf(MoreItem.Settings), picked)
  }
}
