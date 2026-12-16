package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The palette is the style guide's black and white one, and its words stay readable on every background they sit on. */
class WaypointPaletteTest {
  private fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)

  @Test
  fun the_palette_matches_the_style_guide() {
    val expected =
      mapOf(
        WaypointPalette.Background to "#000000",
        WaypointPalette.Surface to "#121212",
        WaypointPalette.SurfaceHover to "#1E1E1E",
        WaypointPalette.Rule to "#2A2A2A",
        WaypointPalette.Text to "#FFFFFF",
        WaypointPalette.SecondaryText to "#B8B8B8",
        WaypointPalette.Finished to "#9A9A9A",
        WaypointPalette.Quiet to "#9A9A9A",
        WaypointPalette.OnAccent to "#000000",
        WaypointPalette.Accent to "#D0D0D0",
        WaypointPalette.Urgent to "#FF7A70",
        WaypointPalette.Soon to "#FFFFFF",
        WaypointPalette.Money to "#6FD08C",
        WaypointPalette.InputBorder to "#7A7A7A",
      )
    expected.forEach { (color, value) -> assertEquals(value, hex(color)) }
  }

  @Test
  fun text_has_at_least_4_5_to_1_contrast_where_it_sits() {
    val backgrounds = listOf(WaypointPalette.Background, WaypointPalette.Surface, WaypointPalette.SurfaceHover)
    val words = listOf(WaypointPalette.Text, WaypointPalette.SecondaryText, WaypointPalette.Finished, WaypointPalette.Quiet, WaypointPalette.Accent)
    for (back in backgrounds) for (word in words) assertTrue("${hex(word)} on ${hex(back)}", contrast(word, back) >= 4.5)
    assertTrue(contrast(WaypointPalette.OnAccent, WaypointPalette.Accent) >= 4.5)
  }

  @Test
  fun field_border_has_at_least_3_to_1_contrast_on_black() {
    assertTrue(contrast(WaypointPalette.InputBorder, WaypointPalette.Background) >= 3.0)
  }

  private fun contrast(a: Color, b: Color): Double {
    val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (light + 0.05) / (dark + 0.05)
  }

  private fun luminance(color: Color): Double {
    fun channel(c: Float) = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
  }
}
