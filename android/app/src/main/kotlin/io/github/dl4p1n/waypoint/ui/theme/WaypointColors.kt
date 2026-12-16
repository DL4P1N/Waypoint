package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Every colour the app uses, in one place: the style guide's black and white palette (gray theme). To change the
 * palette, change the values here and nothing else, and keep the iPhone's copy in step
 * (composeApp/.../theme/Theme.kt). Screens never use these directly: they read [WaypointTheme.colors] or the Material
 * colour scheme built from them in Theme.kt.
 */
object WaypointPalette {
  /** The page behind everything. */
  val Background = Color(0xFF000000)
  /** Panels, lists, cards, the Undo bar, fields, menus, sheets, dialogs and the picked row in the page list. */
  val Surface = Color(0xFF121212)
  /** A row, chip or menu item while it's pressed or highlighted. */
  val SurfaceHover = Color(0xFF1E1E1E)
  /** Thin 1 dp lines: panel borders, dividers, quiet borders and disabled borders. */
  val Rule = Color(0xFF2A2A2A)
  /** The 1 dp frame of a text field. */
  val InputBorder = Color(0xFF7A7A7A)
  val Text = Color(0xFFFFFFFF)
  /** Details, headings, hints and link buttons. */
  val SecondaryText = Color(0xFFB8B8B8)
  /** Focus, the picked bar, the main button's fill, and checked boxes. Text on it is [OnAccent]. */
  val Accent = Color(0xFFD0D0D0)
  val OnAccent = Color(0xFF000000)
  /** Mark: a task, deadline or exam due today. Never used for mistakes or for anything late. */
  val Urgent = Color(0xFFFF7A70)
  /** Mark: an exam one to three days away. White, as the style guide keeps colour for problems. */
  val Soon = Color(0xFFFFFFFF)
  /** Mark: shopping and money. */
  val Money = Color(0xFF6FD08C)
  /** The least important words (hints, empty lines, footers), disabled text and the check box frame. */
  val Quiet = Color(0xFF9A9A9A)
  /** A done row's title, detail and mark. */
  val Finished = Color(0xFF9A9A9A)
  /** A scroll bar's thumb at rest, and while it's dragged. */
  val ScrollThumb = Color(0xFF484848)
  val ScrollThumbActive = Color(0xFF666666)
  /** Behind dialogs and the open page list. */
  val Scrim = Color(0x99000000)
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
)

val LocalWaypointColors = staticCompositionLocalOf { WaypointColors() }
