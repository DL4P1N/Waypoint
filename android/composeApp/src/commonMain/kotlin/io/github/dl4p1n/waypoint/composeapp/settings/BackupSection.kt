package io.github.dl4p1n.waypoint.composeapp.settings

import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.backup.BackupChoice
import io.github.dl4p1n.waypoint.backup.BackupNames
import io.github.dl4p1n.waypoint.backup.BackupWords
import io.github.dl4p1n.waypoint.backup.ChosenBackup
import io.github.dl4p1n.waypoint.backup.PhoneBackups
import io.github.dl4p1n.waypoint.backup.SavedCopy
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Panel
import io.github.dl4p1n.waypoint.composeapp.ui.PanelLine
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What Settings' Backup needs: the shared [backups] (Android's file, so a backup moves between the phones), a [scope]
 * that lasts as long as the app, so a restore under way always finishes and says so, and the iPhone's own file
 * pickers. [export] offers the file at a path to be saved where the person picks and says whether it was; [pick]
 * opens the picker for a backup and gives a readable path to it. [forgetPicked] deletes the copy the picker made, once
 * the backup has been read from it.
 */
class BackupAccess(
  val backups: PhoneBackups,
  val scope: CoroutineScope,
  val export: (path: String, done: (savedAs: String?) -> Unit) -> Unit,
  val pick: (picked: (path: String) -> Unit) -> Unit,
  val forgetPicked: (path: String) -> Unit = {},
)

/** Backup's state on the Settings page: what it last said, whether it's working, and the backup waiting for Restore. */
class BackupState(private val access: BackupAccess) {
  var status by mutableStateOf<String?>(null)
  var busy by mutableStateOf(false)
  var chosen by mutableStateOf<ChosenBackup?>(null)

  private val backups get() = access.backups

  /** Whether this phone is paired, read when the question comes up: a restore then reaches the other devices too. */
  val paired: Boolean get() = backups.paired

  private fun run(work: suspend () -> Unit) {
    busy = true
    status = null
    access.scope.launch {
      try {
        work()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Each step says what went wrong itself; this only keeps something unforeseen from closing the app.
        status = BackupWords.RESTORE_FAILED
      } finally {
        busy = false
      }
    }
  }

  private fun use(choice: BackupChoice) {
    when (choice) {
      is BackupChoice.Ready -> chosen = choice.chosen
      is BackupChoice.Problem -> status = choice.message
    }
  }

  /** Back up now: writes the file, then the iPhone's picker saves it where the person picks. */
  fun backUpNow() =
    run {
      val path = runCatching { backups.backUp() }.getOrNull()
      if (path == null) {
        status = BackupWords.BACKUP_FAILED
        return@run
      }
      access.export(path) { savedAs ->
        backups.discardOutgoing(path)
        if (savedAs != null) status = BackupWords.backedUp(savedAs)
      }
    }

  /** Restore a backup...: the picker, then the file is checked before anything changes. */
  fun pickBackup() {
    status = null
    access.pick { path ->
      run {
        // The backup is copied in to be checked, so the picker's copy can go whatever comes of it: Restore and Cancel
        // both use the checked copy, which they delete themselves.
        try {
          use(backups.prepare(path))
        } finally {
          access.forgetPicked(path)
        }
      }
    }
  }

  fun restoreCopy(copy: SavedCopy) = run { use(backups.prepare(copy)) }

  fun confirm() {
    val ready = chosen ?: return
    chosen = null
    run { status = backups.restore(ready) }
  }

  fun cancel() {
    chosen?.let(backups::discard)
    chosen = null
  }
}

/** Settings, Backup, as on Android: Back up now, Restore a backup..., the daily copy and the copies on this phone. */
@Composable
internal fun BackupSection(state: BackupState, backups: PhoneBackups) {
  val copies by backups.copies.collectAsState()
  val daily by backups.daily.collectAsState()
  val dailyFailed by backups.dailyFailed.collectAsState()
  GroupHeading(BackupWords.SECTION)
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      PrimaryButton(BackupWords.BACK_UP_NOW, state::backUpNow, enabled = !state.busy)
      OutlinedButton(BackupWords.RESTORE, state::pickBackup, enabled = !state.busy)
    }
    Note(BackupWords.ABOUT_IPHONE)
    Appearing(state.status) { StatusWords(it) }
  }
  Column(Modifier.padding(top = 12.dp)) {
    CheckRow(BackupWords.DAILY, daily, onCheckedChange = backups::setDaily, last = true)
  }
  Changing(daily && dailyFailed) { failed ->
    if (failed) Note(BackupWords.DAILY_FAILED, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp))
  }
  Note(BackupWords.DAILY_NOTE, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp))
  GroupHeading(BackupWords.COPIES_HEADING)
  Changing(copies.isEmpty()) { empty ->
    if (empty) {
      Note(BackupWords.NO_COPIES, Modifier.padding(start = PageMargins.Start, end = PageMargins.End))
    } else {
      Panel(
        rows =
          copies.map { copy ->
            @Composable {
              PanelLine(BackupNames.label(copy)) {
                LinkButton(BackupWords.RESTORE_CONFIRM, { if (!state.busy) state.restoreCopy(copy) }, description = "${BackupWords.RESTORE_CONFIRM} ${BackupNames.label(copy)}")
              }
            }
          },
        keys = copies,
      )
    }
  }
}

/** The PC's plain question before a restore, with Cancel and Restore, in the app's own dialog. */
@Composable
internal fun BoxScope.RestoreDialog(state: BackupState) {
  CenterDialog(state.chosen, onClose = state::cancel, heading = { BackupWords.RESTORE_TITLE }) { chosen ->
    Words(BackupWords.replaceEverything(chosen.fromWhen), WaypointTheme.type.bodyLarge)
    if (state.paired) Words(BackupWords.OTHER_DEVICES, WaypointTheme.type.bodyLarge)
    Note(BackupWords.SAFETY_NOTE)
    DialogButtons(BackupWords.RESTORE_CONFIRM, onConfirm = state::confirm, onDismiss = state::cancel)
  }
}
