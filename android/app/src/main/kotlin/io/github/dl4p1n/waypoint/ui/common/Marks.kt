package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/**
 * The PC's done box: an empty square with a thin grey frame, and a white X in it when done. There's no fill and no
 * tick. It only draws: put it inside the row's own toggle target (48 dp or more), and pass [pressed] from that
 * target so the frame turns the accent while it's held.
 */
@Composable
fun DoneBox(done: Boolean, modifier: Modifier = Modifier, pressed: Boolean = false, size: Dp = 22.dp) {
  val colors = WaypointTheme.colors
  Canvas(modifier.size(size)) {
    val frame = 1.5.dp.toPx()
    val half = frame / 2
    drawRect(
      color = if (pressed) colors.accent else colors.boxFrame,
      topLeft = Offset(half, half),
      size = Size(this.size.width - frame, this.size.height - frame),
      style = Stroke(frame),
    )
    if (done) {
      val inset = this.size.width * 0.3f
      val stroke = 1.75.dp.toPx()
      val far = this.size.width - inset
      drawLine(colors.text, Offset(inset, inset), Offset(far, far), stroke, StrokeCap.Square)
      drawLine(colors.text, Offset(far, inset), Offset(inset, far), stroke, StrokeCap.Square)
    }
  }
}

/**
 * The PC's form check box (Hide done, Settings): the same square, filled with the accent and a black tick when
 * checked. Use [CheckRow] for a box with its words; this draws only.
 */
@Composable
fun TickBox(checked: Boolean, modifier: Modifier = Modifier, pressed: Boolean = false, size: Dp = 20.dp) {
  val colors = WaypointTheme.colors
  Canvas(modifier.size(size)) {
    val frame = 1.5.dp.toPx()
    val half = frame / 2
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
      drawRect(
        color = if (pressed) colors.accent else colors.boxFrame,
        topLeft = Offset(half, half),
        size = Size(this.size.width - frame, this.size.height - frame),
        style = Stroke(frame),
      )
    }
  }
}

/** A check box and its words, the whole row one 48 dp target, as in the PC's Settings ("Less see-through"). */
@Composable
fun CheckRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Row(
    modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .toggleable(checked, interaction, indication = null, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    TickBox(checked, pressed = pressed)
    Text(
      text,
      style = MaterialTheme.typography.bodyLarge,
      color = if (enabled) WaypointTheme.colors.text else WaypointTheme.colors.quiet,
      modifier = Modifier.weight(1f).padding(vertical = 8.dp),
    )
  }
}

/**
 * The 3 dp mark beside a row. Pick its colour from WaypointTheme.colors (urgent, soon, school, money, quiet,
 * finished), and give it a height, such as Modifier.fillMaxHeight() inside a Row(Modifier.height(IntrinsicSize.Min)).
 */
@Composable
fun MarkBar(color: Color, modifier: Modifier = Modifier) {
  Box(modifier.width(3.dp).background(color))
}
