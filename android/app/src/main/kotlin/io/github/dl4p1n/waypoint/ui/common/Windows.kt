package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import io.github.dl4p1n.waypoint.ui.theme.TextSizedWindow

/*
 * Compose's dialogs and menus, which open in windows of their own, with the text size picked in Settings, Look. Use
 * these rather than Compose's (WindowsTest checks that every screen does).
 */

@Composable
fun Dialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
  androidx.compose.ui.window.Dialog(onDismissRequest, properties) { TextSizedWindow(content) }
}

@Composable
fun AlertDialog(
  onDismissRequest: () -> Unit,
  confirmButton: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  dismissButton: (@Composable () -> Unit)? = null,
  title: (@Composable () -> Unit)? = null,
  text: (@Composable () -> Unit)? = null,
  shape: Shape = AlertDialogDefaults.shape,
  containerColor: Color = AlertDialogDefaults.containerColor,
  tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
) {
  androidx.compose.material3.AlertDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = { TextSizedWindow(confirmButton) },
    modifier = modifier,
    dismissButton = sized(dismissButton),
    title = sized(title),
    text = sized(text),
    shape = shape,
    containerColor = containerColor,
    tonalElevation = tonalElevation,
  )
}

private fun sized(part: (@Composable () -> Unit)?): (@Composable () -> Unit)? = part?.let { { TextSizedWindow(it) } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerDialog(
  onDismissRequest: () -> Unit,
  confirmButton: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  dismissButton: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  androidx.compose.material3.DatePickerDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = { TextSizedWindow(confirmButton) },
    modifier = modifier,
    dismissButton = sized(dismissButton),
  ) {
    TextSizedWindow { content() }
  }
}

@Composable
fun DropdownMenu(
  expanded: Boolean,
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  shape: Shape = MenuDefaults.shape,
  containerColor: Color = MenuDefaults.containerColor,
  tonalElevation: Dp = MenuDefaults.TonalElevation,
  shadowElevation: Dp = MenuDefaults.ShadowElevation,
  border: BorderStroke? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  androidx.compose.material3.DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismissRequest,
    modifier = modifier,
    shape = shape,
    containerColor = containerColor,
    tonalElevation = tonalElevation,
    shadowElevation = shadowElevation,
    border = border,
  ) {
    TextSizedWindow { content() }
  }
}
