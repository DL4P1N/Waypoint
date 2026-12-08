package io.github.dl4p1n.waypoint.ui.theme

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.UndoBarTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The theme is the PC's: dark only, square, Selawik with no extra spacing, and the tokens behind Material's slots. */
@RunWith(AndroidJUnit4::class)
class ThemeTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun material_reads_the_waypoint_tokens() {
    lateinit var scheme: ColorScheme
    lateinit var tokens: WaypointColors
    lateinit var shapes: Shapes
    lateinit var type: Typography
    compose.setContent {
      WaypointTheme {
        scheme = MaterialTheme.colorScheme
        tokens = WaypointTheme.colors
        shapes = MaterialTheme.shapes
        type = MaterialTheme.typography
      }
    }
    compose.waitForIdle()

    assertEquals(WaypointPalette.Background, scheme.background)
    assertEquals(tokens.accent, scheme.primary)
    assertEquals(tokens.onAccent, scheme.onPrimary)
    assertEquals(tokens.surface, scheme.inverseSurface)
    assertEquals(tokens.rule, scheme.outlineVariant)
    assertEquals(tokens.accent, tokens.school)

    val box = Size(100f, 100f)
    val density = Density(1f)
    for (shape in listOf(shapes.extraSmall, shapes.small, shapes.medium, shapes.large, shapes.extraLarge)) {
      assertEquals(0f, shape.topStart.toPx(box, density))
    }

    assertEquals(FontWeight.Light, type.headlineSmall.fontWeight)
    assertEquals(24.sp, type.headlineSmall.fontSize)
    assertEquals(FontWeight.Normal, type.labelLarge.fontWeight)
    for (style in listOf(type.bodyLarge, type.bodyMedium, type.labelLarge, type.titleSmall, type.headlineSmall)) {
      assertEquals(Selawik, style.fontFamily)
      assertEquals(0.sp, style.letterSpacing)
    }
  }

  @Test
  fun the_undo_bar_offers_undo_and_close() {
    var undone = false
    var closed = false
    compose.setContent { WaypointTheme { UndoBar("Marked Made up errand done", "Undo", { undone = true }, { closed = true }) } }

    compose.onNodeWithText("Marked Made up errand done").assertExists()
    compose.onNodeWithText("Undo").performClick()
    compose.onNodeWithTag(UndoBarTags.CLOSE).performClick()

    assertTrue(undone)
    assertTrue(closed)
  }
}
