package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The PC's accent themes, with the exact colours from ThemePalette.cs (Themes.All). Gray is the default. Each theme
 * changes the accent, and mono also turns the due-today mark white (exam-soon is white in every theme) and the money mark light grey. The
 * neutrals (background, surface, words) are the same in every theme.
 */
enum class AccentTheme(
  /** The name the PC saves and shows, in lower case: "gray", "blue", "amber", "teal", "mono". */
  val key: String,
  val accent: Color,
  val urgent: Color = WaypointPalette.Urgent,
  val soon: Color = WaypointPalette.Soon,
  val money: Color = WaypointPalette.Money,
) {
  Gray("gray", WaypointPalette.Accent),
  Blue("blue", Color(0xFF6CB2FF)),
  Amber("amber", Color(0xFFFFB547)),
  Teal("teal", Color(0xFF4FD1C5)),
  Mono("mono", Color(0xFFFFFFFF), urgent = Color(0xFFFFFFFF), soon = Color(0xFFFFFFFF), money = Color(0xFFC8C8C8));

  /** The theme's colours: the shared neutrals with this theme's accent and marks. */
  fun colors(): WaypointColors = WaypointColors(accent = accent, school = accent, urgent = urgent, soon = soon, money = money)

  companion object {
    val Default = Gray

    /** The theme saved under [key], or the default for anything else, as the PC does. */
    fun find(key: String?): AccentTheme = entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: Default
  }
}
