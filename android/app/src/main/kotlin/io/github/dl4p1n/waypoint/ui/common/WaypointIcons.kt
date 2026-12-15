package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The bottom bar's and More's line icons, from the approved navigation mockup: 1.5 dp square-cap strokes in a 24 dp
 * box, drawn white so an Icon's tint sets their colour. Rectangles and circles are written as paths.
 */
object WaypointIcons {
  val Home: ImageVector by lazy { icon("Home", "M3 11 12 4l9 7", "M5 10v10h14V10", "M10 20v-6h4v6") }

  /** A checked box, for To do. */
  val Todo: ImageVector by lazy { icon("To do", rect(4f, 4f, 16f, 16f), "m8 12 3 3 5-6") }

  /** A calendar page, for Week. */
  val Week: ImageVector by lazy { icon("Week", rect(3f, 5f, 18f, 16f), "M3 10h18M8 3v4M16 3v4", "M7 14h3M14 14h3M7 17h3") }

  /** A banknote, for Budget. */
  val Budget: ImageVector by lazy {
    icon(
      "Budget",
      rect(2.5f, 6f, 19f, 12f),
      "M14 9.5h-2.6a1.25 1.25 0 0 0 0 2.5h1.2a1.25 1.25 0 0 1 0 2.5H10",
      "M12 8.3v1.2M12 14.5v1.2",
      thick = listOf("M5 9h.01M19 15h.01" to 2f),
    )
  }

  /** Three dots, for More. */
  val More: ImageVector by lazy { icon("More", thick = listOf("M5 12h.01M12 12h.01M19 12h.01" to 3f)) }

  /** A clock, for Waiting on. */
  val Waiting: ImageVector by lazy { icon("Waiting on", circle(12f, 12f, 8.5f), "M12 7v5l3 2") }

  /** A moon, for Bedtime. */
  val Bedtime: ImageVector by lazy { icon("Bedtime", "M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z") }

  val Lists: ImageVector by lazy { icon("Lists", "M9 6h11M9 12h11M9 18h11", "M4 6h1M4 12h1M4 18h1") }

  val Notes: ImageVector by lazy { icon("Notes", "M5 3h10l4 4v14H5z", "M15 3v4h4", "M8 12h8M8 16h6") }

  val History: ImageVector by lazy { icon("History", "M4 12a8 8 0 1 0 2.3-5.6", "M4 4v4h4", "M12 8v4l3 2") }

  /** A magnifier, for Find. */
  val Find: ImageVector by lazy { icon("Find", circle(10.5f, 10.5f, 6.5f), "m15.5 15.5 5 5") }

  /** An eight-tooth square gear, for Settings. */
  val Settings: ImageVector by lazy {
    icon(
      "Settings",
      "M10.26 5.01 L10.17 2.58 L13.83 2.58 L13.74 5.01 L15.71 5.83 L17.37 4.04 L19.96 6.63 L18.17 8.29 L18.99 10.26 " +
        "L21.42 10.17 L21.42 13.83 L18.99 13.74 L18.17 15.71 L19.96 17.37 L17.37 19.96 L15.71 18.17 L13.74 18.99 " +
        "L13.83 21.42 L10.17 21.42 L10.26 18.99 L8.29 18.17 L6.63 19.96 L4.04 17.37 L5.83 15.71 L5.01 13.74 L2.58 13.83 " +
        "L2.58 10.17 L5.01 10.26 L5.83 8.29 L4.04 6.63 L6.63 4.04 L8.29 5.83Z",
      circle(12f, 12f, 3f),
    )
  }

  private fun rect(x: Float, y: Float, w: Float, h: Float) = "M$x ${y}h${w}v${h}h${-w}z"

  private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

  private fun icon(name: String, vararg paths: String, thick: List<Pair<String, Float>> = emptyList()): ImageVector {
    val builder = ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    val strokes = paths.map { it to 1.5f } + thick
    for ((path, width) in strokes) {
      builder.addPath(
        pathData = addPathNodes(path),
        fill = null,
        stroke = SolidColor(Color.White),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
        strokeLineMiter = 4f,
      )
    }
    return builder.build()
  }
}
