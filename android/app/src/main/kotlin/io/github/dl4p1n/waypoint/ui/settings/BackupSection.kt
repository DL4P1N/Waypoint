package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.CalmRows
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.backup.BackupCopy
import io.github.dl4p1n.waypoint.backup.BackupFiles
import io.github.dl4p1n.waypoint.backup.BackupWords
import io.github.dl4p1n.waypoint.backup.Backups
import io.github.dl4p1n.waypoint.backup.PendingRestore
import io.github.dl4p1n.waypoint.backup.Prepared
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object BackupTags {
  const val BACK_UP_NOW = "backup-now"
  const val RESTORE = "backup-restore"
  const val DAILY = "backup-daily"
  const val STATUS = "backup-status"
  const val CONFIRM = "backup-confirm"
  const val OTHER_DEVICES = "backup-other-devices"

  fun copy(name: String) = "backup-copy-$name"
}

/** Settings, Backup: Back up now, Restore a backup..., and the daily copies kept on the phone. */
@Composable
fun BackupSection() {
  val app = WaypointApp.of(LocalContext.current)
  BackupSection(app.backups, app.scope)
}

/**
 * The section, given where its work runs. [scope] outlives the page, so a restore that's under way always finishes
 * and says so, even if the page is left meanwhile.
 */
@Composable
fun BackupSection(backups: Backups, scope: CoroutineScope) {
  val copies by backups.copies.collectAsStateWithLifecycle()
  val daily by backups.daily.collectAsStateWithLifecycle()
  val dailyFailed by backups.dailyFailed.collectAsStateWithLifecycle()
  var status by remember { mutableStateOf<String?>(null) }
  var busy by remember { mutableStateOf(false) }
  var pending by remember { mutableStateOf<PendingRestore?>(null) }

  fun run(work: suspend () -> Unit) {
    busy = true
    status = null
    scope.launch {
      try {
        work()
      } catch (_: Exception) {
        // Each step says what went wrong itself; this only keeps something unforeseen from closing the app.
        status = BackupWords.RESTORE_FAILED
      } finally {
        busy = false
      }
    }
  }

  fun use(prepared: Prepared) {
    when (prepared) {
      is Prepared.Ready -> pending = prepared.pending
      is Prepared.Problem -> status = prepared.message
    }
  }

  val create =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
      if (uri != null) {
        run { status = runCatching { BackupWords.backedUp(backups.backUpTo(uri)) }.getOrDefault(BackupWords.BACKUP_FAILED) }
      }
    }
  val open =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) run { use(backups.prepare(uri)) }
    }

  Column {
    SettingsSectionTitle(BackupWords.SECTION)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      PrimaryButton(
        BackupWords.BACK_UP_NOW,
        onClick = { create.launch(backups.suggestedName()) },
        enabled = !busy,
        modifier = Modifier.testTag(BackupTags.BACK_UP_NOW),
      )
      SecondaryButton(
        BackupWords.RESTORE,
        onClick = { open.launch(arrayOf("*/*")) },
        enabled = !busy,
        modifier = Modifier.testTag(BackupTags.RESTORE),
      )
    }
    Note(BackupWords.ABOUT)
    AppearWith(status) {
      Text(
        it,
        style = MaterialTheme.typography.bodyMedium,
        color = WaypointTheme.colors.text,
        modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag(BackupTags.STATUS),
      )
    }
    CheckRow(BackupWords.DAILY, daily, backups::setDaily, Modifier.padding(top = 8.dp).testTag(BackupTags.DAILY))
    Appear(daily && dailyFailed) { Note(BackupWords.DAILY_FAILED) }
    Note(BackupWords.DAILY_NOTE)
    Text(
      BackupWords.COPIES_HEADING,
      style = MaterialTheme.typography.labelMedium,
      color = WaypointTheme.colors.secondaryText,
      modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
    Appear(copies.isEmpty()) { Note(BackupWords.NO_COPIES) }
    CalmRows(copies, key = { it }) { copy -> CopyRow(copy, enabled = !busy) { run { use(backups.prepare(copy)) } } }
  }

  pending?.let { ready ->
    RestoreDialog(
      question = BackupWords.replaceEverything(ready.fromWhen),
      otherDevices = backups.paired,
      onRestore = {
        pending = null
        run { status = backups.restore(ready) }
      },
      onCancel = {
        pending = null
        backups.discard(ready)
      },
    )
  }
}

@Composable
private fun CopyRow(copy: BackupCopy, enabled: Boolean, onRestore: () -> Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(BackupFiles.label(copy), style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.text, modifier = Modifier.weight(1f))
    LinkButton(BackupWords.RESTORE_CONFIRM, onRestore, enabled = enabled, modifier = Modifier.testTag(BackupTags.copy(copy.name)))
  }
}

/** The PC's plain question before a restore, with Cancel and Restore. */
@Composable
private fun RestoreDialog(question: String, otherDevices: Boolean, onRestore: () -> Unit, onCancel: () -> Unit) {
  AlertDialog(
    onDismissRequest = onCancel,
    shape = RectangleShape,
    containerColor = WaypointTheme.colors.surface,
    tonalElevation = 0.dp,
    modifier = Modifier.dialogIn().border(1.dp, WaypointTheme.colors.rule),
    title = { Text(BackupWords.RESTORE_TITLE, style = MaterialTheme.typography.titleMedium) },
    text = {
      Column {
        Text(question, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text)
        // Only while this phone is paired: the restore then puts the backup back on the other devices too.
        if (otherDevices) {
          Text(BackupWords.OTHER_DEVICES, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text, modifier = Modifier.padding(top = 8.dp).testTag(BackupTags.OTHER_DEVICES))
        }
        Note(BackupWords.SAFETY_NOTE, Modifier.padding(top = 8.dp))
      }
    },
    confirmButton = { ButtonPair(BackupWords.RESTORE_CONFIRM, onConfirm = onRestore, onDismiss = onCancel, modifier = Modifier.testTag(BackupTags.CONFIRM)) },
  )
}
