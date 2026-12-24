package io.github.dl4p1n.waypoint.composeapp.notify

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import io.github.dl4p1n.waypoint.notify.AskForNotifications
import io.github.dl4p1n.waypoint.notify.NotificationsOffReason
import io.github.dl4p1n.waypoint.notify.NotificationsOffWords
import kotlinx.coroutines.flow.StateFlow

/**
 * Asking, once and skippably, to show notifications, as the Android app's setup note. [shouldAsk] is true until it's
 * been answered here (Allow, then the phone's own question, or Skip) or the phone already knows. The iPhone's is
 * in iosMain; nothing asks on the Android target, which only compiles these screens.
 */
interface NotificationPermission {
  val shouldAsk: StateFlow<Boolean>

  /** Why nothing can show, for as long as that's so, or null while it can or the question above is still up. */
  val off: StateFlow<NotificationsOffReason?>

  /** Asks the phone, which shows its own question. */
  fun allow()

  /** Not now: the question goes, and [off]'s line stays with a way to turn them on. */
  fun skip()

  /** Turns them on from [off]'s line: the phone's own question if it hasn't been asked, or the phone's settings. */
  fun turnOn()
}

/** The Android app's words (SetupWords). */
object AskWords {
  const val NOTIFICATIONS = "Waypoint shows your reminders as notifications. Allow them?"
  const val ALLOW = "Allow"
  const val SKIP = "Skip"
}

/**
 * The card at the top of To do, Home and Settings while notifications haven't been asked about, as Android's: one plain line, then Skip
 * and Allow, on the surface with a 2 dp accent bar at its left. It folds away calmly once answered.
 */
@Composable
fun NotificationsAsk(permission: NotificationPermission) {
  val ask by permission.shouldAsk.collectAsState()
  Appearing(if (ask) Unit else null) {
    NoticeCard(AskWords.NOTIFICATIONS) {
      OutlinedButton(AskWords.SKIP, permission::skip, small = true)
      OutlinedButton(AskWords.ALLOW, permission::allow, small = true)
    }
  }
}

/**
 * The line at the top of Home and Settings for as long as notifications are off, as Android's (NotificationsOffNote):
 * it says so and has the button that turns them on. Gone once they're on.
 */
@Composable
fun NotificationsOffNote(permission: NotificationPermission) {
  val off by permission.off.collectAsState()
  Appearing(off) { reason ->
    NoticeCard(NotificationsOffWords.OFF) {
      OutlinedButton(if (AskForNotifications.asksThePhone(reason)) NotificationsOffWords.ALLOW else NotificationsOffWords.OPEN_SETTINGS, permission::turnOn, small = true)
    }
  }
}

@Composable
private fun NoticeCard(text: String, buttons: @Composable RowScope.() -> Unit) {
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
      Words(text, WaypointTheme.type.bodyLarge)
      Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), content = buttons)
    }
  }
}
