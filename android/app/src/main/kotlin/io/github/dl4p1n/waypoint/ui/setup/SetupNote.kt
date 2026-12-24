package io.github.dl4p1n.waypoint.ui.setup

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.CalmChange
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.todo.TodoCard
import kotlinx.coroutines.launch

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
 * A card at the top of To do and Home while something reminders need hasn't been asked for yet. Each one is a single
 * plain line, and Skip always works. If exact alarms stay off, that's said once, plainly, through [say]. [onAnswered]
 * runs after each answer.
 */
@Composable
fun SetupNote(say: (String) -> Unit, onAnswered: () -> Unit = {}) {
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
      onAnswered()
      // Allowed now: whatever was held goes out.
      app.scope.launch { app.catchUp() }
    }

  // Said once, after the exact alarm question has been answered and they're still off.
  LaunchedEffect(step, refresh) {
    if (step == null && !app.alarms.canRingOnTime() && !app.settings.inexactNoted) {
      app.settings.inexactNoted = true
      say(SetupWords.INEXACT)
    }
  }

  // A card fades and lifts in, gives way to the next as each is answered, and folds away after the last.
  AppearWith(step) { shownStep ->
    CalmChange(shownStep) { current ->
      SetupStepCard(current, app, context, { askNotifications.launch(it) }) {
        refresh++
        onAnswered()
      }
    }
  }
}

@Composable
private fun SetupStepCard(step: SetupStep, app: WaypointApp, context: android.content.Context, ask: (String) -> Unit, refresh: () -> Unit) {
  when (step) {
    SetupStep.Notifications ->
      SetupCard(
        text = SetupWords.NOTIFICATIONS,
        action = SetupWords.ALLOW,
        onAction = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ask(Manifest.permission.POST_NOTIFICATIONS) },
        onSkip = {
          app.settings.notificationsAnswered = true
          refresh()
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
          refresh()
        },
      )
  }
}

/** A card at the top of To do in the PC's card look: the surface, square, a 2 dp accent bar, then Skip and the main action. */
@Composable
fun SetupCard(text: String, action: String, onAction: () -> Unit, onSkip: () -> Unit) {
  TodoCard {
    Column(Modifier.padding(top = 14.dp, bottom = 10.dp, end = 8.dp)) {
      Text(text, style = MaterialTheme.typography.bodyLarge)
      ButtonPair(confirm = action, onConfirm = onAction, dismiss = SetupWords.SKIP, onDismiss = onSkip, outlined = true, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
    }
  }
}
