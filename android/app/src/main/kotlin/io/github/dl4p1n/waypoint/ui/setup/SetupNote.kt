package io.github.dl4p1n.waypoint.ui.setup

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dl4p1n.waypoint.WaypointApp

/** The only setup there is: asking, once and skippably, for what reminders need. */
enum class SetupStep { Notifications, ExactAlarms }

object SetupWords {
  const val NOTIFICATIONS = "Waypoint shows your reminders as notifications. Allow them?"
  const val EXACT_ALARMS = "To ring right on time, reminders need permission to set alarms. You can turn it on in settings."
  const val INEXACT = "Alarms aren't allowed to ring right on time, so reminders may come a few minutes late."
  const val ALLOW = "Allow"
  const val OPEN_SETTINGS = "Open settings"
  const val SKIP = "Skip"
}

fun setupStep(app: WaypointApp): SetupStep? =
  when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !app.notifier.allowed() && !app.settings.notificationsAnswered ->
      SetupStep.Notifications
    !app.alarms.canRingOnTime() && !app.settings.exactAlarmsAnswered -> SetupStep.ExactAlarms
    else -> null
  }

/**
 * A card at the top of To do while something reminders need hasn't been asked for yet. Each one is a single plain
 * line, and Skip always works. If exact alarms stay off, that's said once, plainly, through [say].
 */
@Composable
fun SetupNote(say: (String) -> Unit) {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  var refresh by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) {
    refresh++
    onPauseOrDispose {}
  }

  val step = remember(refresh) { setupStep(app) }
  val askNotifications =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      app.settings.notificationsAnswered = true
      refresh++
    }

  // Said once, after the exact alarm question has been answered and they're still off.
  LaunchedEffect(step, refresh) {
    if (step == null && !app.alarms.canRingOnTime() && !app.settings.inexactNoted) {
      app.settings.inexactNoted = true
      say(SetupWords.INEXACT)
    }
  }

  when (step) {
    SetupStep.Notifications ->
      SetupCard(
        text = SetupWords.NOTIFICATIONS,
        action = SetupWords.ALLOW,
        onAction = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
        onSkip = {
          app.settings.notificationsAnswered = true
          refresh++
        },
      )
    SetupStep.ExactAlarms ->
      SetupCard(
        text = SetupWords.EXACT_ALARMS,
        action = SetupWords.OPEN_SETTINGS,
        onAction = {
          app.settings.exactAlarmsAnswered = true
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.startActivity(Intent(SystemSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
          }
        },
        onSkip = {
          app.settings.exactAlarmsAnswered = true
          refresh++
        },
      )
    null -> Unit
  }
}

@Composable
fun SetupCard(text: String, action: String, onAction: () -> Unit, onSkip: () -> Unit) {
  OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
      Text(text, style = MaterialTheme.typography.bodyLarge)
      Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
        TextButton(onClick = onSkip) { Text(SetupWords.SKIP) }
        FilledTonalButton(onClick = onAction) { Text(action) }
      }
    }
  }
}
