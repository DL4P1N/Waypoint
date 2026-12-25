package io.github.dl4p1n.waypoint.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.TextSize
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import io.github.dl4p1n.waypoint.ui.common.Dialog
import io.github.dl4p1n.waypoint.ui.common.DropdownMenu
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

  /** Everywhere [Measured] is shown, how many dp 10 sp takes there. */
  private val measured = mutableMapOf<String, Float>()

  @Composable
  private fun Measured(where: String) {
    measured[where] = with(LocalDensity.current) { 10.sp.toDp().value }
    Text(where)
  }

  @Test
  fun picking_a_text_size_resizes_the_page_its_dialogs_and_its_menus_at_once() {
    val look = LookStore(MemoryKeyValues())
    var usual = 0f
    compose.setContent {
      usual = with(LocalDensity.current) { 10.sp.toDp().value }
      WaypointTheme(look) {
        LookSection(AccentTheme.Gray, onPick = {}, textSize = look.textSize.value, onPickTextSize = look::setTextSize)
        Measured("page")
        Dialog(onDismissRequest = {}) { Measured("dialog") }
        AlertDialog(onDismissRequest = {}, confirmButton = { Measured("button") }, title = { Measured("title") }, text = { Measured("text") })
        Box { DropdownMenu(expanded = true, onDismissRequest = {}) { Measured("menu") } }
      }
    }
    for (size in listOf(TextSize.Normal, TextSize.ExtraLarge, TextSize.Small)) {
      compose.runOnIdle { look.setTextSize(size) }
      compose.waitForIdle()
      assertEquals(setOf("page", "dialog", "button", "title", "text", "menu"), measured.keys)
      for ((where, dp) in measured) assertEquals("$where at ${size.label}", usual * size.scale, dp, 0.01f)
    }
  }

  @Test
  fun the_text_sizes_are_choices_with_the_picked_one_marked() {
    var size by mutableStateOf(TextSize.Normal)
    compose.setContent { WaypointTheme { LookSection(AccentTheme.Gray, onPick = {}, textSize = size, onPickTextSize = { size = it }) } }
    compose.onNodeWithText(TextSize.LABEL).assertExists()
    compose.onNodeWithTag(LookTags.textSize(TextSize.Normal)).assertIsSelected()
    compose.onNodeWithText("Extra large").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(LookTags.textSize(TextSize.ExtraLarge)).assertIsSelected()
    compose.onNodeWithTag(LookTags.textSize(TextSize.Normal)).assertIsNotSelected()
  }
}
