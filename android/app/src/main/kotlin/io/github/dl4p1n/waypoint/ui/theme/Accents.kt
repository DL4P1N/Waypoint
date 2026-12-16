package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.ui.graphics.Color
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.Look

/**
 * The PC's accent themes: gray, blue, amber, teal and mono, picked in Settings, Look beside the background. Each
 * background has its own shade of each accent (shared/look/themes.json, through the shared [Backgrounds]), so [accent]
 * here is the shade on black and [accentOn] gives it on any page. Mono also turns the due-today mark into the page's
 * words colour and greys the money mark, as on the PC.
 */
enum class AccentTheme(
  /** The shared accent this is. */
  val shared: Accent,
) {
  Gray(Accent.Gray),
  Blue(Accent.Blue),
  Amber(Accent.Amber),
  Teal(Accent.Teal),
  Mono(Accent.Mono);

  /** The name the PC saves and shows, in lower case: "gray", "blue", "amber", "teal", "mono". */
  val key: String get() = shared.key

  /** This accent on the black page. */
  val accent: Color get() = accentOn(Backgrounds.Black)

  val urgent: Color get() = Color(Look(Backgrounds.Black, shared).urgent)
  val soon: Color get() = Color(Look(Backgrounds.Black, shared).soon)
  val money: Color get() = Color(Look(Backgrounds.Black, shared).money)

  /** This accent's shade on [background]. */
  fun accentOn(background: Background): Color = Color(background.accent(shared))

  /** Every colour of [background] with this accent and its marks. */
  fun colors(background: Background = Backgrounds.Default): WaypointColors = WaypointColors.of(Look(background, shared))

  companion object {
    val Default = Gray

    /** The theme saved under [key], or the default for anything else, as the PC does. */
    fun find(key: String?): AccentTheme = entries.first { it.shared == Accent.find(key) }
  }
}
