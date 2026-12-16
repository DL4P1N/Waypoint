package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.dl4p1n.waypoint.look.Backgrounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The accent themes are the PC's (ThemePalette.cs, Themes.All), with gray, the default, unchanged. */
class AccentThemeTest {
  private fun hex(color: Color) = "#%06X".format(color.toArgb() and 0xFFFFFF)

  @Test
  fun the_themes_are_the_pcs_in_its_order() {
    assertEquals(listOf("gray", "blue", "amber", "teal", "mono"), AccentTheme.entries.map { it.key })
    assertEquals(
      listOf("#D0D0D0", "#6CB2FF", "#FFB547", "#4FD1C5", "#FFFFFF"),
      AccentTheme.entries.map { hex(it.accent) },
    )
  }

  @Test
  fun only_mono_changes_the_marks() {
    for (theme in AccentTheme.entries - AccentTheme.Mono) {
      assertEquals("#FF7A70", hex(theme.urgent))
      assertEquals("#FFFFFF", hex(theme.soon))
      assertEquals("#6FD08C", hex(theme.money))
    }
    assertEquals("#FFFFFF", hex(AccentTheme.Mono.urgent))
    assertEquals("#FFFFFF", hex(AccentTheme.Mono.soon))
    assertEquals("#C8C8C8", hex(AccentTheme.Mono.money))
  }

  @Test
  fun gray_is_the_default_and_gives_the_unchanged_palette() {
    assertEquals(AccentTheme.Gray, AccentTheme.Default)
    assertEquals(WaypointColors(), AccentTheme.Gray.colors())
  }

  @Test
  fun a_theme_sets_the_accent_and_the_school_mark_and_keeps_the_neutrals() {
    val amber = AccentTheme.Amber.colors()
    assertEquals(AccentTheme.Amber.accent, amber.accent)
    assertEquals(AccentTheme.Amber.accent, amber.school)
    assertEquals(WaypointPalette.Background, amber.background)
    assertEquals(WaypointPalette.Text, amber.text)
    assertEquals(WaypointPalette.OnAccent, amber.onAccent)
  }

  @Test
  fun a_background_sets_every_surface_and_its_own_accent_shade() {
    val sepia = AccentTheme.Teal.colors(Backgrounds.Sepia)
    assertEquals("#F5EEDC", hex(sepia.background))
    assertEquals("#EDE3CC", hex(sepia.surface))
    assertEquals("#2B2118", hex(sepia.text))
    assertEquals("#0F6B61", hex(sepia.accent))
    assertEquals("#0F6B61", hex(sepia.school))
    assertEquals("#FFFFFF", hex(sepia.onAccent))
    assertEquals("#A8231B", hex(sepia.urgent))
    assertEquals("#2B2118", hex(sepia.soon))
    assertEquals("#8C7A62", hex(sepia.inputBorder))
    assertFalse(sepia.dark)
    val light = AccentTheme.Mono.colors(Backgrounds.Light)
    assertEquals("#111111", hex(light.accent))
    assertEquals("#111111", hex(light.urgent))
    assertEquals("#4A4A4A", hex(light.money))
  }

  @Test
  fun words_on_the_accent_stay_readable_on_every_background() {
    for (page in Backgrounds.all) for (theme in AccentTheme.entries) {
      val colors = theme.colors(page)
      val ratio = contrast(colors.onAccent, colors.accent)
      assert(ratio >= 4.5) { "${page.name} ${theme.key}: $ratio" }
    }
  }

  @Test
  fun a_saved_name_finds_its_theme_and_anything_else_is_gray() {
    assertEquals(AccentTheme.Teal, AccentTheme.find("teal"))
    assertEquals(AccentTheme.Blue, AccentTheme.find(" Blue "))
    assertEquals(AccentTheme.Gray, AccentTheme.find(null))
    assertEquals(AccentTheme.Gray, AccentTheme.find("purple"))
  }

  @Test
  fun black_words_stay_readable_on_every_accent() {
    for (theme in AccentTheme.entries) {
      val ratio = contrast(WaypointPalette.OnAccent, theme.accent)
      assert(ratio >= 4.5) { "${theme.key}: $ratio" }
    }
  }

  private fun contrast(a: Color, b: Color): Double {
    fun lum(c: Color): Double {
      fun ch(v: Float) = if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
      return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }
    val (light, dark) = listOf(lum(a), lum(b)).sortedDescending()
    return (light + 0.05) / (dark + 0.05)
  }
}
