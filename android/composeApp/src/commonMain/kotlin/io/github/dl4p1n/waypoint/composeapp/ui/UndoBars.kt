package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import kotlinx.coroutines.delay

/*
 * The Undo bar with everything the Android app's has (UndoBar.kt there): what just happened, read out, a small
 * outlined action, an optional second action on a line of its own, and ✕. Parts.kt's UndoBar is the plain one To do
 * uses; this is the same bar with the extras, and [UndoBarHost] shows one opening and closing calmly.
 */

/**
 * What the bar says: [text], and [action] ("Undo") when there's something to undo. A [second] action, such as a
 * correction's "Also for 2 like it", puts the buttons on a line of their own under the words. [id] tells two equal
 * messages apart, so the same words shown twice restart the bar's timer.
 */
data class UndoMessage(val text: String, val action: String? = "Undo", val second: String? = null, val id: Long = 0)

/** The bar on its own: a surface panel in a 1 dp rule frame, 16 dp in from the screen's sides. */
@Composable
fun UndoBar(
  text: String,
  action: String?,
  onAction: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  second: String? = null,
  onSecond: () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  Column(
    modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 8.dp).background(colors.surface).border(1.dp, colors.rule)
  ) {
    Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Words(text, WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
      if (action != null && second == null) OutlinedButton(action, onAction, small = true)
      LinkButton("✕", onClose, description = "Close")
    }
    if (second != null) {
      Row(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (action != null) OutlinedButton(action, onAction, small = true)
        OutlinedButton(second, onSecond, small = true)
      }
    }
  }
}

/**
 * Shows [message] in an [UndoBar] while it isn't null, opening and closing calmly ([Appearing]). With
 * [timeoutMillis], the bar closes itself ([onClose]) that long after each new message, as Android's does.
 */
@Composable
fun UndoBarHost(
  message: UndoMessage?,
  onAction: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  onSecond: () -> Unit = {},
  timeoutMillis: Long? = 6_000,
) {
  if (message != null && timeoutMillis != null) {
    LaunchedEffect(message) {
      delay(timeoutMillis)
      onClose()
    }
  }
  Appearing(message, modifier) { shown -> UndoBar(shown.text, shown.action, onAction, onClose, second = shown.second, onSecond = onSecond) }
}
