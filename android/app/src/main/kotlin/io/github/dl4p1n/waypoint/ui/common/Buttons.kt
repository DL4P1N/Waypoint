package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

private val ButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
private val MinHeight = TouchTarget
private val SmallPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)

/**
 * The main action, the PC's default button: accent fill and black words. Pressed, it turns white, as the PC's does
 * on hover. Use one per screen or card, first in its row.
 */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Button(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    interactionSource = interaction,
    contentPadding = ButtonPadding,
    border = BorderStroke(1.dp, if (enabled) colors.accent else colors.rule),
    colors =
      ButtonDefaults.buttonColors(
        containerColor = pressColor(pressed, rest = colors.accent, held = colors.text),
        contentColor = colors.onAccent,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = colors.quiet,
      ),
    elevation = null,
    modifier = modifier.focusRing().heightIn(min = MinHeight),
  ) {
    Text(text)
  }
}

/**
 * Any other button, the PC's plain one: a 1 dp white frame and white words. Pressed, it fills with the accent and
 * the words go black. [quiet] gives the PC's page-action look, with a thin rule frame instead ("Week view").
 */
@Composable
fun SecondaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  quiet: Boolean = false,
) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    interactionSource = interaction,
    contentPadding = ButtonPadding,
    border = BorderStroke(1.dp, if (!enabled || quiet) colors.rule else colors.text),
    colors =
      ButtonDefaults.outlinedButtonColors(
        containerColor = pressColor(pressed, rest = colors.accent.copy(alpha = 0f), held = colors.accent),
        contentColor = pressColor(pressed, rest = colors.text, held = colors.onAccent),
        disabledContainerColor = Color.Transparent,
        disabledContentColor = colors.quiet,
      ),
    modifier = modifier.focusRing().heightIn(min = MinHeight),
  ) {
    Text(text)
  }
}

/**
 * The style guide's small outlined button (36 dp, 13 sp), for inside a list or a top bar: "Undo", "Start over". It
 * sits in a 44 dp tall target.
 */
@Composable
fun SmallButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    interactionSource = interaction,
    contentPadding = SmallPadding,
    border = BorderStroke(1.dp, if (enabled) colors.text else colors.rule),
    colors =
      ButtonDefaults.outlinedButtonColors(
        containerColor = pressColor(pressed, rest = colors.accent.copy(alpha = 0f), held = colors.accent),
        contentColor = pressColor(pressed, rest = colors.text, held = colors.onAccent),
        disabledContainerColor = Color.Transparent,
        disabledContentColor = colors.quiet,
      ),
    modifier = modifier.focusRing().heightIn(min = 36.dp),
  ) {
    Text(text, style = MaterialTheme.typography.labelMedium)
  }
}

/** The PC's small link button ("Hide this", "Not now"): no frame, secondary words. */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  TextButton(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    colors =
      ButtonDefaults.textButtonColors(contentColor = WaypointTheme.colors.secondaryText, disabledContentColor = WaypointTheme.colors.quiet),
    modifier = modifier.focusRing().heightIn(min = MinHeight),
  ) {
    Text(text)
  }
}

/**
 * A form's or dialog's buttons, as the PC lays them out: at the end, [dismiss] outlined and then the main action.
 * Put it at the bottom of a dialog or form. [outlined] draws the action outlined too, for a card on a page that already
 * has its one filled button.
 */
@Composable
fun ButtonPair(
  confirm: String,
  onConfirm: () -> Unit,
  modifier: Modifier = Modifier,
  dismiss: String = "Cancel",
  onDismiss: () -> Unit,
  confirmEnabled: Boolean = true,
  outlined: Boolean = false,
) {
  Row(
    modifier,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
  ) {
    SecondaryButton(dismiss, onDismiss)
    if (outlined) SecondaryButton(confirm, onConfirm, enabled = confirmEnabled) else PrimaryButton(confirm, onConfirm, enabled = confirmEnabled)
  }
}
