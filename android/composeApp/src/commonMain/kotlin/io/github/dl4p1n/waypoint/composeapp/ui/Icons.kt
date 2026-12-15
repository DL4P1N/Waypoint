package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/**
 * The navigation's icons, from the approved B mockup's SVGs: a 24 box, 1.5 strokes with square caps and mitred
 * corners, no fills except the few dots (drawn as small filled squares, which is what a zero-length square-capped
 * stroke draws). Every path is drawn white and [NavIcon] tints it.
 */
object WaypointIcons {
  val Home = icon("Home", strokes = listOf("M3 11L12 4L21 11", "M5 10V20H19V10", "M10 20V14H14V20"))
  val Todo = icon("To do", strokes = listOf("M4 4H20V20H4Z", "M8 12L11 15L16 9"))
  val Week = icon("Week", strokes = listOf("M3 5H21V21H3Z", "M3 10H21M8 3V7M16 3V7", "M7 14H10M14 14H17M7 17H10"))
  val Lists = icon("Lists", strokes = listOf("M9 6H20M9 12H20M9 18H20", "M4 6H5M4 12H5M4 18H5"))
  val Notes = icon("Notes", strokes = listOf("M5 3H15L19 7V21H5Z", "M15 3V7H19", "M8 12H16M8 16H14"))

  /** A banknote with a dollar sign. */
  val Budget =
    icon(
      "Budget",
      strokes =
        listOf(
          "M2.5 6H21.5V18H2.5Z",
          "M14 9.5H11.4A1.25 1.25 0 0 0 11.4 12H12.6A1.25 1.25 0 0 1 12.6 14.5H10",
          "M12 8.3V9.5M12 14.5V15.7",
        ),
      fills = listOf("M4 8H6V10H4Z", "M18 14H20V16H18Z"),
    )

  /** A crescent moon. */
  val Bedtime = icon("Bedtime", strokes = listOf("M20 14.5A8 8 0 1 1 9.5 4A6.5 6.5 0 0 0 20 14.5Z"))

  /** A clock. */
  val WaitingOn = icon("Waiting on", strokes = listOf("M3.5 12A8.5 8.5 0 1 0 20.5 12A8.5 8.5 0 1 0 3.5 12Z", "M12 7V12L15 14"))

  /** A clock with an arrow turning back. */
  val History = icon("History", strokes = listOf("M4 12A8 8 0 1 0 6.3 6.4", "M4 4V8H8", "M12 8V12L15 14"))

  /** An eight-tooth square gear. */
  val Settings =
    icon(
      "Settings",
      strokes =
        listOf(
          "M10.26 5.01L10.17 2.58L13.83 2.58L13.74 5.01L15.71 5.83L17.37 4.04L19.96 6.63L18.17 8.29L18.99 10.26L21.42 10.17L21.42 13.83L18.99 13.74L18.17 15.71L19.96 17.37L17.37 19.96L15.71 18.17L13.74 18.99L13.83 21.42L10.17 21.42L10.26 18.99L8.29 18.17L6.63 19.96L4.04 17.37L5.83 15.71L5.01 13.74L2.58 13.83L2.58 10.17L5.01 10.26L5.83 8.29L4.04 6.63L6.63 4.04L8.29 5.83Z",
          "M9 12A3 3 0 1 0 15 12A3 3 0 1 0 9 12Z",
        ),
    )

  /** Three dots. */
  val More = icon("More", fills = listOf("M3.5 10.5H6.5V13.5H3.5Z", "M10.5 10.5H13.5V13.5H10.5Z", "M17.5 10.5H20.5V13.5H17.5Z"))

  /** A magnifier. */
  val Find = icon("Find", strokes = listOf("M4 10.5A6.5 6.5 0 1 0 17 10.5A6.5 6.5 0 1 0 4 10.5Z", "M15.5 15.5L20.5 20.5"))

  private fun icon(name: String, strokes: List<String> = emptyList(), fills: List<String> = emptyList()): ImageVector {
    val white = SolidColor(Color.White)
    val builder = ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    strokes.forEach { path ->
      builder.addPath(
        pathData = addPathNodes(path),
        stroke = white,
        strokeLineWidth = 1.5f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      )
    }
    fills.forEach { path -> builder.addPath(pathData = addPathNodes(path), fill = white) }
    return builder.build()
  }
}

/** One of [WaypointIcons], [size] square (22 dp, as the mockup), in [color]. Decorative: its label says what it is. */
@Composable
fun NavIcon(icon: ImageVector, color: Color = WaypointTheme.colors.text, modifier: Modifier = Modifier, size: Dp = 22.dp) {
  Image(rememberVectorPainter(icon), contentDescription = null, modifier = modifier.size(size), colorFilter = ColorFilter.tint(color))
}
