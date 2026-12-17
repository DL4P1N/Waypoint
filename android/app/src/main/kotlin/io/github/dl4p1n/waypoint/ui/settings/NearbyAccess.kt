package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

/** Where the phone stands on the Nearby devices permission (docs/design/sync-design.md 6.3). */
enum class NearbyState {
  /** Granted, or the phone is older than Android 13 and needs nothing. */
  Granted,
  /** Not granted, and not refused yet: explain, then ask. */
  Ask,
  /** Refused: pairing by code still works, and the app's settings can turn it on. */
  Denied,
}

object NearbyWords {
  const val ASK = "To find and reach your PC on your Wi-Fi, Waypoint needs to see nearby devices. It doesn't use your location."
  const val ALLOW = "Allow"
  const val DENIED =
    "Nearby devices is off for Waypoint, so it may not be able to reach your PC. You can still pair with the code. To turn it on, open settings, then Permissions."
  const val OPEN_SETTINGS = "Open settings"
}

object NearbyTags {
  const val NOTE = "nearby-note"
  const val ALLOW = "nearby-allow"
  const val OPEN_SETTINGS = "nearby-open-settings"
}

/** Whether Waypoint may reach devices on the home network under Android 13 and later's Nearby devices permission. */
fun nearbyGranted(context: Context): Boolean =
  Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

/** The state and the two things a person can do about it. */
class NearbyAccess(val state: NearbyState, val allow: () -> Unit, val openSettings: () -> Unit)

/**
 * Nothing here asks by itself: [NearbyAccess.allow] is only called from the Allow button, which only shows once
 * pairing has started or sync couldn't reach the PC. [isGranted] is the real check unless a test swaps it.
 */
@Composable
fun rememberNearbyAccess(isGranted: (Context) -> Boolean = ::nearbyGranted): NearbyAccess {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  var refresh by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) {
    refresh++
    onPauseOrDispose {}
  }
  val launcher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
      app.settings.nearbyDenied = !ok
      refresh++
      // Now that it can, a paired phone tries its PC again.
      if (ok) app.scope.launch { app.sync.syncNow() }
    }
  val state =
    remember(refresh) {
      when {
        isGranted(context) -> NearbyState.Granted.also { app.settings.nearbyDenied = false }
        app.settings.nearbyDenied -> NearbyState.Denied
        else -> NearbyState.Ask
      }
    }
  return NearbyAccess(
    state = state,
    allow = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) launcher.launch(Manifest.permission.NEARBY_WIFI_DEVICES) },
    openSettings = { context.startActivity(appSettingsIntent(context)) },
  )
}

/** Waypoint's own page in the phone's settings, where Permissions can be turned on. */
fun appSettingsIntent(context: Context): Intent =
  Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** The explanation with Allow, or the refused message with Open settings. Nothing at all once it's granted. */
@Composable
fun NearbyNote(state: NearbyState, onAllow: () -> Unit, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
  // Folds away once it's granted.
  AppearWith(state.takeIf { it != NearbyState.Granted }) { state -> NearbyNoteContent(state, onAllow, onOpenSettings, modifier) }
}

@Composable
private fun NearbyNoteContent(state: NearbyState, onAllow: () -> Unit, onOpenSettings: () -> Unit, modifier: Modifier) {
  Column(modifier.padding(top = 12.dp)) {
    Text(
      if (state == NearbyState.Ask) NearbyWords.ASK else NearbyWords.DENIED,
      style = MaterialTheme.typography.bodyMedium,
      color = WaypointTheme.colors.text,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(NearbyTags.NOTE),
    )
    if (state == NearbyState.Ask) {
      PrimaryButton(NearbyWords.ALLOW, onAllow, modifier = Modifier.padding(top = 10.dp).testTag(NearbyTags.ALLOW))
    } else {
      SecondaryButton(NearbyWords.OPEN_SETTINGS, onClick = onOpenSettings, modifier = Modifier.padding(top = 10.dp).testTag(NearbyTags.OPEN_SETTINGS))
    }
  }
}
