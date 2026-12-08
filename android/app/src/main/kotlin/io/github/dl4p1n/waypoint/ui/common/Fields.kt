package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/**
 * The PC's text box (FieldBox): square, the surface fill, a 1 dp rule frame that turns the accent while typing, and
 * the hint inside the box in secondary text rather than a floating label.
 */
@Composable
fun WaypointField(
  value: String,
  onValueChange: (String) -> Unit,
  placeholder: String,
  modifier: Modifier = Modifier,
  singleLine: Boolean = true,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  trailingIcon: (@Composable () -> Unit)? = null,
) {
  val colors = WaypointTheme.colors
  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    placeholder = { Text(placeholder, color = colors.secondaryText) },
    singleLine = singleLine,
    textStyle = MaterialTheme.typography.bodyLarge,
    shape = RectangleShape,
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    trailingIcon = trailingIcon,
    colors =
      OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.rule,
        cursorColor = colors.accent,
        focusedTextColor = colors.text,
        unfocusedTextColor = colors.text,
      ),
    modifier = modifier,
  )
}
