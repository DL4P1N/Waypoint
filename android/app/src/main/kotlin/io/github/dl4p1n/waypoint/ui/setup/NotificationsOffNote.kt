package io.github.dl4p1n.waypoint.ui.setup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings as SystemSettings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.notify.NotificationsOffWords
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.TodoCard

/** What stops reminders from showing on this phone. */
enum class NotificationsOffState {
  /** Android shows nothing from Waypoint. */
  All,
  /** Only Android's Reminders category for Waypoint is off. */
  Reminders,
}

object NotificationsOffTags {
  const val NOTE = "notifications-off"
  const val OPEN = "notifications-off-open"
}

/** Read from Android each time, never from what was answered before. Null while reminders can show. */
fun notificationsOff(app: WaypointApp): NotificationsOffState? =
  when {
    !app.notifier.allowed() -> NotificationsOffState.All
    !app.notifier.canRemind() -> NotificationsOffState.Reminders
    else -> null
  }

/** Waypoint's notifications in Android's settings, or one category's ([channel]) when that's what is off. */
fun openNotificationSettings(context: Context, channel: String? = null) {
  val all = Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)
  if (channel == null) return context.startActivity(all)
  try {
    context.startActivity(
      Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(SystemSettings.EXTRA_APP_PACKAGE, context.packageName)
        .putExtra(SystemSettings.EXTRA_CHANNEL_ID, channel)
    )
  } catch (_: ActivityNotFoundException) {
    context.startActivity(all)
  }
}

/**
 * The top of Home: what To do asks for reminders ([SetupNote]), so a phone that only ever shows Home is asked too, and
 * then, for as long as reminders can't show, a line saying so. Nothing at all once everything is on.
 */
@Composable
fun HomeNotices(say: (String) -> Unit) {
  val app = WaypointApp.of(LocalContext.current)
  var refresh by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) {
    refresh++
    onPauseOrDispose {}
  }
  Column {
    SetupNote(say, onAnswered = { refresh++ })
    // The question already says it, until it's answered.
    val off = remember(refresh) { notificationsOff(app).takeIf { setupStep(app) != SetupStep.Notifications } }
    AppearWith(off) { TodoCard { NotificationsOffLine(it, Modifier.padding(top = 14.dp, bottom = 12.dp, end = 10.dp)) } }
  }
}

/** The same line at the top of Settings. */
@Composable
fun NotificationsOffSection() {
  val app = WaypointApp.of(LocalContext.current)
  var refresh by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) {
    refresh++
    onPauseOrDispose {}
  }
  AppearWith(remember(refresh) { notificationsOff(app) }) { NotificationsOffLine(it, Modifier.padding(top = 12.dp)) }
}

@Composable
private fun NotificationsOffLine(state: NotificationsOffState, modifier: Modifier) {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  NotificationsOffLine(state, onOpen = { openNotificationSettings(context, app.notifier.remindersChannel.takeIf { state == NotificationsOffState.Reminders }) }, modifier)
}

@Composable
fun NotificationsOffLine(state: NotificationsOffState, onOpen: () -> Unit, modifier: Modifier = Modifier) {
  Column(modifier) {
    Text(
      if (state == NotificationsOffState.All) NotificationsOffWords.OFF else NotificationsOffWords.REMINDERS_OFF,
      style = MaterialTheme.typography.bodyLarge,
      color = WaypointTheme.colors.text,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(NotificationsOffTags.NOTE),
    )
    SecondaryButton(NotificationsOffWords.OPEN_SETTINGS, onClick = onOpen, modifier = Modifier.padding(top = 10.dp).testTag(NotificationsOffTags.OPEN))
  }
}
