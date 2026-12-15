package io.github.dl4p1n.waypoint.composeapp.notify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import kotlinx.coroutines.flow.StateFlow

/**
 * Asking, once and skippably, to show notifications, as the Android app's setup note. [shouldAsk] is true until it's
 * been answered here (Allow, then the phone's own question, or Skip) or the phone already knows. The iPhone's is
 * in iosMain; nothing asks on the Android target, which only compiles these screens.
 */
interface NotificationPermission {
  val shouldAsk: StateFlow<Boolean>

  /** Asks the phone, which shows its own question. */
  fun allow()

  /** Not now, and not again: Settings on the phone can still turn them on. */
  fun skip()
}

/** The Android app's words (SetupWords). */
object AskWords {
  const val NOTIFICATIONS = "Waypoint shows your reminders as notifications. Allow them?"
  const val ALLOW = "Allow"
  const val SKIP = "Skip"
}

/**
 * The card at the top of To do while notifications haven't been asked about, as Android's: one plain line, then Skip
 * and Allow, on the surface with a 2 dp accent bar at its left. It folds away calmly once answered.
 */
@Composable
fun NotificationsAsk(permission: NotificationPermission) {
  val ask by permission.shouldAsk.collectAsState()
  Appearing(if (ask) Unit else null) {
    val colors = WaypointTheme.colors
    Row(
      Modifier.fillMaxWidth()
        .padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 4.dp)
        .height(IntrinsicSize.Min)
        .background(colors.surface)
        .border(1.dp, colors.rule)
    ) {
      Box(Modifier.width(2.dp).fillMaxHeight().background(colors.accent))
      Column(Modifier.weight(1f).padding(start = 14.dp, end = 12.dp, top = 14.dp, bottom = 12.dp)) {
        Words(AskWords.NOTIFICATIONS, WaypointTheme.type.bodyLarge)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
          OutlinedButton(AskWords.SKIP, permission::skip, small = true)
          OutlinedButton(AskWords.ALLOW, permission::allow, small = true)
        }
      }
    }
  }
}
