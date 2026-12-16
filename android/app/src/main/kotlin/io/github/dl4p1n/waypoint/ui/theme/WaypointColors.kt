package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.Look

/**
 * The black page's colours (gray accent), the defaults of [WaypointColors]. Every value comes from the shared palette
 * (android/shared, look/Look.kt), which the shared tests check against shared/look/themes.json, so the iPhone and the
 * PC draw the same. Screens never use these directly: they read [WaypointTheme.colors] or the Material colour scheme
 * built from them in Theme.kt, so the background picked in Settings, Look recolours them.
 */
object WaypointPalette {
  private val black = Backgrounds.Black

  /** The page behind everything. */
  val Background = Color(black.background)
  /** Panels, lists, cards, the Undo bar, fields, menus, sheets, dialogs and the picked row in the page list. */
  val Surface = Color(black.surface)
  /** A row, chip or menu item while it's pressed or highlighted. */
  val SurfaceHover = Color(black.surfaceHover)
  /** Thin 1 dp lines: panel borders, dividers, quiet borders and disabled borders. */
  val Rule = Color(black.rule)
  /** The 1 dp frame of a text field. */
  val InputBorder = Color(black.inputBorder)
  val Text = Color(black.primaryText)
  /** Details, headings, hints and link buttons. */
  val SecondaryText = Color(black.secondaryText)
  /** Focus, the picked bar, the main button's fill, and checked boxes. Text on it is [OnAccent]. */
  val Accent = Color(black.accent(io.github.dl4p1n.waypoint.look.Accent.Gray))
  val OnAccent = Color(black.onAccent)
  /** Mark: a task, deadline or exam due today. Never used for mistakes or for anything late. */
  val Urgent = Color(black.urgent)
  /** Mark: an exam one to three days away. The words colour, as the style guide keeps colour for problems. */
  val Soon = Color(black.soon)
  /** Mark: shopping and money. */
  val Money = Color(black.money)
  /** The least important words (hints, empty lines, footers), disabled text and the check box frame. */
  val Quiet = Color(black.quietText)
  /** A done row's title, detail and mark. */
  val Finished = Color(black.quietText)
  /** A scroll bar's thumb at rest, and while it's dragged. */
  val ScrollThumb = Color(black.scrollThumb)
  val ScrollThumbActive = Color(black.scrollThumbHover)
  /** Behind dialogs and the open page list. */
  val Scrim = Color(black.scrim)
}

/** The colours screens read, by what they mean. Use `WaypointTheme.colors.urgent` and so on. */
@Immutable
data class WaypointColors(
  val background: Color = WaypointPalette.Background,
  val surface: Color = WaypointPalette.Surface,
  val surfaceHover: Color = WaypointPalette.SurfaceHover,
  val rule: Color = WaypointPalette.Rule,
  val inputBorder: Color = WaypointPalette.InputBorder,
  val text: Color = WaypointPalette.Text,
  val secondaryText: Color = WaypointPalette.SecondaryText,
  val accent: Color = WaypointPalette.Accent,
  val onAccent: Color = WaypointPalette.OnAccent,
  val urgent: Color = WaypointPalette.Urgent,
  val soon: Color = WaypointPalette.Soon,
  /** Mark: any other deadline or exam. The PC uses the accent for it. */
  val school: Color = WaypointPalette.Accent,
  val money: Color = WaypointPalette.Money,
  val quiet: Color = WaypointPalette.Quiet,
  val finished: Color = WaypointPalette.Finished,
  /** The 1 dp frame of an open check box. */
  val boxFrame: Color = WaypointPalette.Quiet,
  val scrollThumb: Color = WaypointPalette.ScrollThumb,
  val scrollThumbActive: Color = WaypointPalette.ScrollThumbActive,
  val scrim: Color = WaypointPalette.Scrim,
  /** A focused field's or button's 2 dp outline. */
  val focus: Color = WaypointPalette.Text,
  /** A dark page, so the system bars get light icons. */
  val dark: Boolean = true,
) {
  companion object {
    /** Every colour of [look]: its background's surfaces and words, with its accent and marks. */
    fun of(look: Look): WaypointColors {
      val bg = look.background
      val accent = Color(look.accentColor)
      return WaypointColors(
        background = Color(bg.background),
        surface = Color(bg.surface),
        surfaceHover = Color(bg.surfaceHover),
        rule = Color(bg.rule),
        inputBorder = Color(bg.inputBorder),
        text = Color(bg.primaryText),
        secondaryText = Color(bg.secondaryText),
        accent = accent,
        onAccent = Color(bg.onAccent),
        urgent = Color(look.urgent),
        soon = Color(look.soon),
        school = accent,
        money = Color(look.money),
        quiet = Color(bg.quietText),
        finished = Color(bg.quietText),
        boxFrame = Color(bg.quietText),
        scrollThumb = Color(bg.scrollThumb),
        scrollThumbActive = Color(bg.scrollThumbHover),
        scrim = Color(bg.scrim),
        focus = Color(bg.focusOutline),
        dark = bg.dark,
      )
    }
  }
}

val LocalWaypointColors = staticCompositionLocalOf { WaypointColors() }
