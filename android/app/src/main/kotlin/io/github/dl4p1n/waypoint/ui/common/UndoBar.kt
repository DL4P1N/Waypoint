package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object UndoBarTags {
  const val BAR = "undo-bar"
  const val CLOSE = "undo-bar-close"
  const val SECOND = "undo-bar-second"
}

/**
 * The Undo bar: a surface panel with a 1 dp rule frame, the message, a small outlined Undo when there's something to
 * undo, and a ✕. Put it in a Scaffold's snackbarHost: `snackbarHost = { UndoBarHost(state) }`, and show messages with
 * `state.showSnackbar(message, actionLabel = "Undo")`.
 */
@Composable
fun UndoBarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
  SnackbarHost(state, modifier) { data -> UndoBar(data) }
}

@Composable
fun UndoBar(data: SnackbarData, modifier: Modifier = Modifier) {
  UndoBar(
    message = data.visuals.message,
    action = data.visuals.actionLabel,
    onAction = data::performAction,
    onClose = data::dismiss,
    modifier = modifier,
  )
}

/**
 * The bar on its own, for a page that shows it somewhere other than a Scaffold's host. A [second] action, such as a
 * correction's "Also for 2 like it", puts the buttons on a line of their own under the message.
 */
@Composable
fun UndoBar(
  message: String,
  action: String?,
  onAction: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  second: String? = null,
  onSecond: () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  Surface(
    color = colors.surface,
    contentColor = colors.text,
    shape = RectangleShape,
    modifier = modifier.fillMaxWidth().padding(horizontal = PageMargins.Start, vertical = 8.dp).border(1.dp, colors.rule).testTag(UndoBarTags.BAR),
  ) {
    Column {
      Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
          message,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.weight(1f).padding(end = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (action != null && second == null) SmallButton(action, onAction)
        IconButton(
          onClick = onClose,
          colors = IconButtonDefaults.iconButtonColors(contentColor = colors.secondaryText),
          modifier = Modifier.testTag(UndoBarTags.CLOSE),
        ) {
          Icon(painterResource(R.drawable.ic_dismiss), contentDescription = "Close", modifier = Modifier.size(20.dp))
        }
      }
      if (second != null) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (action != null) SmallButton(action, onAction)
          SmallButton(second, onSecond, modifier = Modifier.testTag(UndoBarTags.SECOND))
        }
      }
    }
  }
}
