package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/**
 * One choice in a row of them, the PC's ChoiceList: a 1 dp rule frame, the hover fill while pressed, and, once
 * picked, the surface fill, an accent frame and SemiBold words, so it doesn't rely on colour alone. [leading] goes
 * before the words, such as a theme's swatch. Put a row of these in a Modifier.selectableGroup().
 */
@Composable
fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Row(
    modifier
      .heightIn(min = 48.dp)
      .selectable(selected, interaction, indication = null, role = Role.RadioButton, onClick = onClick)
      .padding(vertical = 4.dp)
      .background(
        pressColor(
          pressed && !selected,
          rest = calmColor(if (selected) colors.surface else colors.surface.copy(alpha = 0f)),
          held = colors.surfaceHover,
        )
      )
      .border(1.dp, calmColor(if (selected) colors.accent else colors.rule))
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    leading?.invoke()
    Text(
      text,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = if (selected) FontWeight.SemiBold else null,
      color = colors.text,
    )
  }
}
