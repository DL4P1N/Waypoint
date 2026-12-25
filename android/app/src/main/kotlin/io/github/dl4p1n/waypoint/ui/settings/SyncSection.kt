package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.SyncProblems
import io.github.dl4p1n.waypoint.sync.engine.SyncStatus
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.launch

object SyncTags {
  const val STATUS = "sync-status"
  const val CLOCK_NOTE = "sync-clock-note"
  const val PAIR = "sync-pair"
  const val STOP = "sync-stop"
  const val STOP_DIALOG = "sync-stop-dialog"
  const val STOP_CONFIRM = "sync-stop-confirm"
}

/** Settings, Sync with your PC: off, paired with its last sync, or asking to pair again. */
@Composable
fun SyncSection() {
  val app = WaypointApp.of(LocalContext.current)
  val status by app.sync.status.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  LaunchedEffect(Unit) { app.sync.refresh() }
  val nearby = rememberNearbyAccess()
  SyncSectionContent(
    status = status,
    zone = ZoneId.systemDefault(),
    onPair = { nav?.open(SyncPair) },
    onStop = { app.scope.launch { app.sync.stop() } },
    nearby = nearby.state,
    onAllowNearby = nearby.allow,
    onOpenNearbySettings = nearby.openSettings,
  )
}

/** What the section says for [status]. Times are shown in [zone]. */
@Composable
fun SyncSectionContent(
  status: SyncStatus,
  zone: ZoneId,
  onPair: () -> Unit,
  onStop: () -> Unit,
  nearby: NearbyState = NearbyState.Granted,
  onAllowNearby: () -> Unit = {},
  onOpenNearbySettings: () -> Unit = {},
) {
  var confirming by remember { mutableStateOf(false) }
  val pc = status.pcName ?: SyncWords.YOUR_PC
  Column {
    SettingsSectionTitle(SyncWords.SECTION)
    when (status.state) {
      PairState.UNPAIRED, PairState.RESTORED -> {
        val line =
          when {
            status.state == PairState.RESTORED -> SyncWords.RESTORED
            status.problem == "removed" || status.problem == "unknown" -> SyncWords.REMOVED
            else -> SyncWords.OFF
          }
        StatusLine(line)
        PrimaryButton(SyncWords.PAIR, onPair, modifier = Modifier.padding(top = 12.dp).testTag(SyncTags.PAIR))
      }
      PairState.PAIRED -> {
        StatusLine(pairedLine(status, pc, zone))
        AppearWith(status.clockNote) { Note(SyncWords.clocksApart(pc, it), Modifier.testTag(SyncTags.CLOCK_NOTE)) }
        // Only when sync couldn't reach the PC, and never while unpaired.
        Appear(status.problem == "not_near" || status.problem == "local_network") { NearbyNote(nearby, onAllowNearby, onOpenNearbySettings) }
        SecondaryButton(SyncWords.stop(pc), onClick = { confirming = true }, modifier = Modifier.padding(top = 12.dp).testTag(SyncTags.STOP))
      }
    }
  }
  if (confirming) {
    AlertDialog(
      onDismissRequest = { confirming = false },
      shape = RectangleShape,
      containerColor = WaypointTheme.colors.surface,
      tonalElevation = 0.dp,
      modifier = Modifier.dialogIn().border(1.dp, WaypointTheme.colors.rule).testTag(SyncTags.STOP_DIALOG),
      text = { Text(SyncWords.STOP_QUESTION, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text) },
      confirmButton = {
        ButtonPair(
          SyncWords.STOP_CONFIRM,
          onConfirm = {
            confirming = false
            onStop()
          },
          onDismiss = { confirming = false },
          modifier = Modifier.testTag(SyncTags.STOP_CONFIRM),
        )
      },
    )
  }
}

/** The line for a paired phone: what went wrong last, or when it last synced. */
fun pairedLine(status: SyncStatus, pc: String, zone: ZoneId): String {
  // Local Network is the iPhone's permission; Android's own (Nearby devices) is the note under Not near your PC.
  status.problem?.let { return SyncProblems.words(if (it == "local_network") "not_near" else it, pc) }
  val at = status.syncedAt ?: return SyncWords.paired(pc)
  val time = LocalTime.ofInstant(Instant.ofEpochMilli(at), zone)
  return SyncWords.synced(pc, kotlinx.datetime.LocalTime(time.hour, time.minute))
}

@Composable
private fun StatusLine(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = WaypointTheme.colors.text,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(SyncTags.STATUS),
  )
}
