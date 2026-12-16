package io.github.dl4p1n.waypoint.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Look recolours the whole app as soon as a theme is picked, and remembers it. */
@RunWith(AndroidJUnit4::class)
class LookSectionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun picking_a_theme_recolours_everything_at_once() {
    var accent by mutableStateOf(AccentTheme.Default)
    var shown = Color.Unspecified
    var primary = Color.Unspecified
    var urgent = Color.Unspecified
    compose.setContent {
      WaypointTheme(accent) {
        shown = WaypointTheme.colors.accent
        primary = MaterialTheme.colorScheme.primary
        urgent = WaypointTheme.colors.urgent
        LookSection(accent, onPick = { accent = it })
      }
    }
    compose.onNodeWithText(SAVED_AS_YOU_GO).assertExists()
    compose.onNodeWithTag(LookTags.theme(AccentTheme.Gray)).assertIsSelected()
    assertEquals(AccentTheme.Gray.accent, shown)

    compose.onNodeWithTag(LookTags.theme(AccentTheme.Amber)).performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(LookTags.theme(AccentTheme.Amber)).assertIsSelected()
    compose.onNodeWithTag(LookTags.theme(AccentTheme.Gray)).assertIsNotSelected()
    assertEquals(AccentTheme.Amber.accent, shown)
    assertEquals(AccentTheme.Amber.accent, primary)

    compose.onNodeWithText("mono").performClick()
    compose.waitForIdle()
    assertEquals(Color.White, urgent)
  }

  @Test
  fun the_picked_theme_is_remembered() {
    val prefs = context.getSharedPreferences("look-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    assertEquals(AccentTheme.Gray, LookStore(prefs).accent.value)
    LookStore(prefs).setAccent(AccentTheme.Teal)
    assertEquals(AccentTheme.Teal, LookStore(prefs).accent.value)
    assertEquals("teal", prefs.getString("theme", null))
  }

  @Test
  fun picking_a_background_recolours_the_page_and_the_accent_shade() {
    var page by mutableStateOf(Backgrounds.Default)
    var background = Color.Unspecified
    var accent = Color.Unspecified
    compose.setContent {
      WaypointTheme(AccentTheme.Blue, page) {
        background = MaterialTheme.colorScheme.background
        accent = WaypointTheme.colors.accent
        LookSection(AccentTheme.Blue, onPick = {}, background = page, onPickBackground = { page = it })
      }
    }
    compose.onNodeWithTag(LookTags.background(Backgrounds.Black)).assertIsSelected()
    assertEquals(Color(0xFF000000), background)

    compose.onNodeWithText("Sepia").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(LookTags.background(Backgrounds.Sepia)).assertIsSelected()
    compose.onNodeWithTag(LookTags.background(Backgrounds.Black)).assertIsNotSelected()
    assertEquals(Color(0xFFF5EEDC), background)
    assertEquals(Color(0xFF2A5A9E), accent)
  }

  @Test
  fun the_picked_background_is_remembered() {
    val prefs = context.getSharedPreferences("look-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    assertEquals(Backgrounds.Black, LookStore(prefs).background.value)
    LookStore(prefs).setBackground(Backgrounds.Midnight)
    assertEquals(Backgrounds.Midnight, LookStore(prefs).background.value)
    assertEquals("midnight", prefs.getString("look_background", null))
  }
}
