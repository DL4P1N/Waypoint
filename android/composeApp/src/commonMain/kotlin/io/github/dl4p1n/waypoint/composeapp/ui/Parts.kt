package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * The small parts every iPhone screen is built from, drawn as the Android app draws them (ui/common there): square,
 * flat, the PC's look. Plain Compose Foundation, so the iPhone needs no Material library.
 */

/** Page margins, as on Android: the PC's 28 left and 24 right, made phone sized. */
object PageMargins {
  val Start = 20.dp
  val End = 16.dp
}

/** Words in the theme's colours. */
@Composable
fun Words(
  text: String,
  style: TextStyle,
  modifier: Modifier = Modifier,
  color: Color = WaypointTheme.colors.text,
  strike: Boolean = false,
  align: TextAlign? = null,
) {
  BasicText(
    text,
    modifier,
    style = style.copy(color = color, textDecoration = if (strike) TextDecoration.LineThrough else null, textAlign = align ?: TextAlign.Unspecified),
  )
}

/** A 1 dp rule across the page. */
@Composable
fun Rule(modifier: Modifier = Modifier) {
  Box(modifier.fillMaxWidth().height(1.dp).background(WaypointTheme.colors.rule))
}

/** A quiet group heading over rows ("Today", "Overdue"), 20 dp above and 8 dp below. */
@Composable
fun SectionHeading(text: String) {
  Words(
    text,
    WaypointTheme.type.titleSmall,
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 20.dp, bottom = 8.dp).semantics { heading() },
    color = WaypointTheme.colors.secondaryText,
  )
}

/** A smaller heading inside a group ("Scheduled", "To do"). */
@Composable
fun SubHeading(text: String) {
  Words(
    text,
    WaypointTheme.type.labelMedium,
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 4.dp, bottom = 4.dp).semantics { heading() },
    color = WaypointTheme.colors.secondaryText,
  )
}

/** The PC's done box: an empty square with a thin grey frame, and a white X in it when done. */
@Composable
fun DoneBox(done: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp, frame: Color = WaypointTheme.colors.boxFrame) {
  val colors = WaypointTheme.colors
  Canvas(modifier.size(size)) {
    val line = 1.5.dp.toPx()
    val half = line / 2
    drawRect(color = frame, topLeft = Offset(half, half), size = Size(this.size.width - line, this.size.height - line), style = Stroke(line))
    if (done) {
      val inset = this.size.width * 0.3f
      val far = this.size.width - inset
      val stroke = 1.75.dp.toPx()
      drawLine(colors.text, Offset(inset, inset), Offset(far, far), stroke, StrokeCap.Square)
      drawLine(colors.text, Offset(far, inset), Offset(inset, far), stroke, StrokeCap.Square)
    }
  }
}

/** The PC's form check box (Hide done): filled with the accent and a black tick when checked. */
@Composable
fun TickBox(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 18.dp) {
  val colors = WaypointTheme.colors
  Canvas(modifier.size(size)) {
    val line = 1.5.dp.toPx()
    val half = line / 2
    if (checked) {
      drawRect(colors.accent)
      val w = this.size.width
      val tick =
        Path().apply {
          moveTo(w * 0.22f, w * 0.52f)
          lineTo(w * 0.42f, w * 0.72f)
          lineTo(w * 0.78f, w * 0.30f)
        }
      drawPath(tick, colors.onAccent, style = Stroke(1.75.dp.toPx(), cap = StrokeCap.Square))
    } else {
      drawRect(colors.boxFrame, topLeft = Offset(half, half), size = Size(this.size.width - line, this.size.height - line), style = Stroke(line))
    }
  }
}

/** The 3 dp mark beside a row. */
@Composable
fun MarkBar(color: Color, modifier: Modifier = Modifier) {
  Box(modifier.width(3.dp).background(color))
}

/** Three lines, the button for the page list. */
@Composable
fun MenuGlyph(modifier: Modifier = Modifier, color: Color = WaypointTheme.colors.text) {
  Canvas(modifier.size(24.dp)) {
    val stroke = 2.dp.toPx()
    val left = size.width * 0.15f
    val right = size.width * 0.85f
    for (y in listOf(0.27f, 0.5f, 0.73f)) drawLine(color, Offset(left, size.height * y), Offset(right, size.height * y), stroke)
  }
}

/** An arrow pointing up and right, the capture box's send button. */
@Composable
fun SendGlyph(color: Color, modifier: Modifier = Modifier) {
  Canvas(modifier.size(22.dp)) {
    val stroke = 2.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.5f, w * 0.82f), Offset(w * 0.5f, w * 0.2f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.24f, w * 0.44f), Offset(w * 0.5f, w * 0.18f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.76f, w * 0.44f), Offset(w * 0.5f, w * 0.18f), stroke, StrokeCap.Square)
  }
}

/** A flat button: the accent fill with black words for the main one, otherwise a 1 dp frame. */
@Composable
fun FlatButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, main: Boolean = false) {
  val colors = WaypointTheme.colors
  Box(
    modifier
      .heightIn(min = 44.dp)
      .background(if (main) colors.accent else colors.surface)
      .border(1.dp, if (main) colors.accent else colors.rule)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 18.dp, vertical = 10.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge, color = if (main) colors.onAccent else colors.text)
  }
}

/** A text button in secondary words, as the PC's link buttons ("Undo"). */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String = text) {
  Box(
    modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description }.padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge, color = WaypointTheme.colors.text)
  }
}

/** A menu's line: its words, the whole row one target. */
@Composable
fun MenuLine(text: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = PageMargins.Start),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(text, WaypointTheme.type.bodyLarge)
  }
}
