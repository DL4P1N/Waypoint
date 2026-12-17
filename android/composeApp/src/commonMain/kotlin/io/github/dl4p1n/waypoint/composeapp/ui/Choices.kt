package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import io.github.dl4p1n.waypoint.look.CalmMotion
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * Choosing one of a few things, as the PC's ChoiceList and the Android app's ChoiceChip: square, 1 dp frames, and a
 * picked choice that doesn't rely on colour alone (its frame, its fill and SemiBold words all change). Every one is a
 * 44 dp target or more, and says to VoiceOver what it is and whether it's picked.
 */

/**
 * One choice in a row of them: a 1 dp rule frame, the hover fill while pressed, and, once picked, the surface fill,
 * an accent frame and SemiBold words. [leading] goes before the words, such as a swatch. Put a row of these in a
 * Modifier.selectableGroup(), or use [ChoiceChips].
 */
@Composable
fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Row(
    modifier
      .heightIn(min = 44.dp)
      .focusOutline()
      .selectable(selected, interaction, indication = null, role = Role.RadioButton, onClick = onClick)
      // The fill fades in quickly under a finger and out more slowly, and a pick fades its fill and frame in.
      .background(
        calmColor(
          when {
            selected -> colors.surface
            pressed -> colors.surfaceHover
            else -> colors.surfaceHover.copy(alpha = 0f)
          },
          if (pressed) CalmMotion.PRESS_IN_MS else CalmMotion.PRESS_OUT_MS,
        )
      )
      .border(1.dp, calmColor(if (selected) colors.accent else colors.rule))
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
  ) {
    leading?.invoke()
    Words(text, WaypointTheme.type.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal), maxLines = 1)
  }
}

/** [options] as [ChoiceChip]s, wrapping onto more lines when they don't fit; [selected] is the picked one, if any. */
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T?, onSelect: (T) -> Unit, label: (T) -> String, modifier: Modifier = Modifier) {
  FlowRow(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { option -> ChoiceChip(label(option), option == selected, { onSelect(option) }) }
  }
}

/**
 * A segmented choice: [options] side by side, equal widths, in one 1 dp rule frame with rules between them. The
 * picked one is filled with the accent, its words black and SemiBold ("Week" | "Month", "AM" | "PM").
 */
@Composable
fun <T> Segmented(options: List<T>, selected: T?, onSelect: (T) -> Unit, label: (T) -> String, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Row(modifier.height(IntrinsicSize.Min).heightIn(min = 44.dp).border(1.dp, colors.rule).selectableGroup()) {
    options.forEachIndexed { index, option ->
      val picked = option == selected
      if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(colors.rule))
      Box(
        Modifier.weight(1f)
          .fillMaxHeight()
          .heightIn(min = 44.dp)
          .focusOutline()
          .selectable(picked, role = Role.RadioButton, onClick = { onSelect(option) })
          .background(calmColor(if (picked) colors.accent else colors.accent.copy(alpha = 0f)))
          .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
      ) {
        Words(
          label(option),
          WaypointTheme.type.labelLarge.copy(fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal),
          color = calmColor(if (picked) colors.onAccent else colors.text),
          align = TextAlign.Center,
          maxLines = 1,
        )
      }
    }
  }
}

/**
 * One of a list of choices as a panel's rows ([PanelRow]): a [RadioMark], the words and an optional detail line, the
 * whole row one target. Put the rows in a Modifier.selectableGroup(), or use [RadioList].
 */
@Composable
fun RadioRow(text: String, selected: Boolean, onClick: () -> Unit, last: Boolean, detail: String? = null) {
  PanelRow(last = last, modifier = Modifier.focusOutline().selectable(selected, role = Role.RadioButton, onClick = onClick)) {
    RadioMark(selected, Modifier.padding(end = 12.dp))
    TitleAndDetail(text, detail)
  }
}

/** [options] as one panel of [RadioRow]s. */
@Composable
fun <T> RadioList(
  options: List<T>,
  selected: T?,
  onSelect: (T) -> Unit,
  label: (T) -> String,
  modifier: Modifier = Modifier,
  detail: (T) -> String? = { null },
) {
  Column(modifier.fillMaxWidth().selectableGroup()) {
    options.forEachIndexed { index, option -> RadioRow(label(option), option == selected, { onSelect(option) }, last = index == options.lastIndex, detail = detail(option)) }
  }
}

/** The square radio mark: a thin grey frame, and a white frame with a white square in it when picked. Decorative. */
@Composable
fun RadioMark(selected: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp) {
  val colors = WaypointTheme.colors
  // The frame turns white and the square fades in as it's picked.
  val frame = calmColor(if (selected) colors.text else colors.boxFrame)
  val picked by animateFloatAsState(if (selected) 1f else 0f, Motion.calm(Motion.SHORT), label = "radio")
  Canvas(modifier.size(size).clearAndSetSemantics {}) {
    val line = 1.5.dp.toPx()
    val half = line / 2
    drawRect(frame, topLeft = Offset(half, half), size = Size(this.size.width - line, this.size.height - line), style = Stroke(line))
    if (picked > 0f) {
      val inset = this.size.width * 0.28f
      drawRect(colors.text.copy(alpha = colors.text.alpha * picked), topLeft = Offset(inset, inset), size = Size(this.size.width - inset * 2, this.size.height - inset * 2))
    }
  }
}

/**
 * The square switch: 48 × 28, a 1 dp rule frame with a quiet square knob on the left when off; filled with the accent,
 * its black knob on the right, when on. The knob slides calmly. With [onCheckedChange] null it only shows (inside a
 * [ToggleRow], which is the target).
 */
@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val colors = WaypointTheme.colors
  val knob by animateDpAsState(if (checked) 24.dp else 4.dp, Motion.calm(Motion.SHORT), label = "switch")
  val toggle =
    if (onCheckedChange != null) Modifier.focusOutline().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange) else Modifier
  Box(Modifier.heightIn(min = 44.dp).then(toggle).then(modifier), contentAlignment = Alignment.Center) {
    Box(
      Modifier.size(48.dp, 28.dp)
        .background(calmColor(if (checked) (if (enabled) colors.accent else colors.quiet) else colors.accent.copy(alpha = 0f)))
        .border(1.dp, calmColor(if (checked) colors.inputBorder.copy(alpha = 0f) else colors.inputBorder))
    ) {
      Box(Modifier.offset(x = knob, y = 4.dp).size(20.dp).background(calmColor(if (checked) colors.onAccent else if (enabled) colors.secondaryText else colors.rule)))
    }
  }
}

/** A panel row that turns something on or off: its words (and [detail]), and a [Switch] at the end; the whole row is the target. */
@Composable
fun ToggleRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, last: Boolean, detail: String? = null, enabled: Boolean = true) {
  PanelRow(last = last, modifier = Modifier.focusOutline().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)) {
    TitleAndDetail(text, detail, titleColor = if (enabled) WaypointTheme.colors.text else WaypointTheme.colors.quiet)
    Switch(checked, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp), enabled = enabled)
  }
}

/** A panel row with a [TickBox] (Hide done, a list's entry): the box, its words, the whole row one target. */
@Composable
fun CheckRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, last: Boolean, detail: String? = null) {
  PanelRow(last = last, modifier = Modifier.focusOutline().toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)) {
    TickBox(checked, Modifier.padding(end = 12.dp))
    TitleAndDetail(text, detail)
  }
}
