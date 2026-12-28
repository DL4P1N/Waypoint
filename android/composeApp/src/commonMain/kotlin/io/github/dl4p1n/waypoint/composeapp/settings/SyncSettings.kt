package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.animation.AnimatedContent
import io.github.dl4p1n.waypoint.composeapp.ui.swap
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.BackTopBar
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.PairStep
import io.github.dl4p1n.waypoint.sync.engine.SyncProblems
import io.github.dl4p1n.waypoint.sync.engine.SyncStatus
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** What the iPhone's Sync screens add to the shared words (SyncWords). Plain and kind, no em dashes. */
object IphoneSyncWords {
  const val SYNC_NOW = "Sync now"
  const val SYNCING = "Syncing..."
  const val TYPE = "Type the code"
  const val SCAN_INSTEAD = "Scan the code instead"
  const val POINT = "Point the camera at the code on your PC."
  const val CAMERA_NOT_ALLOWED =
    "Waypoint isn't allowed to use the camera, so type the code instead. To scan, allow it in the iPhone's Settings, under Waypoint, Camera."
  const val LOCAL_NETWORK =
    "Waypoint finds your PC on your Wi-Fi. If it still can't, check that it may: in the iPhone's Settings, under Privacy & Security, Local Network, turn on Waypoint."
}

/** The line for a paired phone: what went wrong last, or when it last synced. Times are shown in [zone]. */
fun pairedLine(status: SyncStatus, pc: String, zone: TimeZone): String {
  status.problem?.let { return SyncProblems.words(it, pc) }
  val at = status.syncedAt ?: return SyncWords.paired(pc)
  return SyncWords.synced(pc, Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).time)
}

/** The line for a phone that isn't paired: off, restored from a backup, or removed on the PC. */
fun unpairedLine(status: SyncStatus): String =
  when {
    status.state == PairState.RESTORED -> SyncWords.RESTORED
    status.problem == "removed" || status.problem == "unknown" -> SyncWords.REMOVED
    else -> SyncWords.OFF
  }

/**
 * Settings, Sync with your PC, as on Android: off with Pair with your PC, or paired with when it last synced, the
 * clock note, Sync now and Stop syncing (which asks first, through [onAskStop]). [onPair] opens [PairScreen]. A new
 * pairing that found settings set differently on the two asks here whose to keep, for as long as that's unanswered.
 */
@Composable
internal fun SyncSection(sync: SyncAccess, onPair: () -> Unit, onAskStop: (String) -> Unit) {
  val engine = remember(sync) { sync.engine() }
  val status by engine.status.collectAsState()
  // Reads the identity file and the database, so off the main thread.
  LaunchedEffect(engine) { withContext(Dispatchers.Default) { engine.refresh() } }
  val pc = status.pcName ?: SyncWords.YOUR_PC
  GroupHeading(SyncWords.SECTION)
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // Paired or not crossfades; within it, the status line crossfades as sync runs and finishes.
    Changing(status.state == PairState.PAIRED) { paired ->
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!paired) {
          StatusWords(unpairedLine(status))
          PrimaryButton(SyncWords.PAIR, onPair)
        } else {
          Changing(if (status.busy) IphoneSyncWords.SYNCING else pairedLine(status, pc, TimeZone.currentSystemDefault())) { StatusWords(it) }
          Reveal(status.settingsQuestion) { KeepSettingsQuestion(pc, enabled = !status.busy) { fromPc -> sync.scope.launch { engine.keepSettings(fromPc) } } }
          Appearing(status.clockNote) { Note(SyncWords.clocksApart(pc, it)) }
          // Only when sync couldn't reach the PC: iOS may not have let Waypoint look on the Wi-Fi.
          Reveal(status.problem == "not_near") { Note(IphoneSyncWords.LOCAL_NETWORK) }
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(IphoneSyncWords.SYNC_NOW, { sync.scope.launch { engine.syncNow() } }, enabled = !status.busy)
            OutlinedButton(SyncWords.stop(pc), { onAskStop(pc) })
          }
        }
      }
    }
  }
}

/**
 * "Which settings do you want to keep?", asked after pairing when a setting is set differently on the phone and the
 * PC (docs/design/sync-design.md 2.3), with Android's words. The two answers are equals, so neither is the filled
 * button. They wait while a sync runs ([enabled]), since the answer is only taken once that sync is over.
 */
@Composable
internal fun KeepSettingsQuestion(pc: String, enabled: Boolean = true, onKeep: (fromPc: Boolean) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    StatusWords(SyncWords.settingsQuestion(pc))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(SyncWords.KEEP_PC_SETTINGS, { onKeep(true) }, enabled = enabled)
      OutlinedButton(SyncWords.KEEP_PHONE_SETTINGS, { onKeep(false) }, enabled = enabled)
    }
  }
}

/** Stop syncing, once the person said yes: tells the PC if it can, then forgets the key. The data stays. */
internal fun stopSyncing(sync: SyncAccess) {
  val engine = sync.engine()
  sync.scope.launch { engine.stop() }
}

/**
 * Pair with your PC, over Settings, with Android's steps and words (docs/design/sync-design.md 6.4). The typed code comes
 * first, since it needs nothing but the keyboard; Scan the code opens the camera, when there is one. Pairing runs in
 * the app's scope, so it finishes and says how it went even if this page is left meanwhile.
 */
@Composable
internal fun PairScreen(sync: SyncAccess, onClose: () -> Unit) {
  val flow = remember(sync) { sync.pairFlow() }
  val step by flow.step.collectAsState()
  val engine = remember(sync) { sync.engine() }
  val status by engine.status.collectAsState()
  var scanning by remember { mutableStateOf(false) }
  var cameraNote by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(flow) {
    // iOS asks about Local Network now, while the person reads the steps, not mid-pairing.
    sync.askForLocalNetwork()
    flow.open()
    if (flow.step.value is PairStep.Start) flow.typeInstead()
  }
  val scanner = sync.scanner
  val scan: (() -> Unit)? =
    scanner?.let {
      {
        cameraNote = null
        scanning = true
      }
    }

  Column(Modifier.fillMaxSize().background(WaypointTheme.colors.background)) {
    BackTopBar("Settings", onClose)
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
      PageTitle(SyncWords.PAIR)
      Column(
        Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Each step crossfades into the next; typing into the code box stays on its step.
        AnimatedContent(
          PairView(scanning && scanner != null, step, asking = status.settingsQuestion && step is PairStep.Done),
          contentKey = { Triple(it.scanning, it.step::class, it.asking) },
          transitionSpec = { swap() },
          label = "pairing step",
        ) { view ->
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (view.scanning && scanner != null) {
              Words(IphoneSyncWords.POINT, WaypointTheme.type.bodyLarge)
              scanner(
                { text ->
                  scanning = false
                  flow.scanned(text)
                },
                { problem ->
                  scanning = false
                  when (problem) {
                    ScanProblem.NoCamera -> flow.noScanner()
                    ScanProblem.NotAllowed -> {
                      cameraNote = IphoneSyncWords.CAMERA_NOT_ALLOWED
                      flow.typeInstead()
                    }
                  }
                },
                Modifier.fillMaxWidth().aspectRatio(1f).border(1.dp, WaypointTheme.colors.rule),
              )
              OutlinedButton(SyncWords.CANCEL, { scanning = false })
            } else if (view.asking) {
              // Paired, and a setting is set differently on the two: the question stands in for the closing words.
              KeepSettingsQuestion((view.step as? PairStep.Done)?.pcName ?: SyncWords.YOUR_PC, enabled = !status.busy) { fromPc -> sync.scope.launch { engine.keepSettings(fromPc) } }
            } else {
              PairStepContent(view.step, cameraNote, flow::edit, flow::submitTyped, flow::typeInstead, scan, flow::confirm, flow::cancel, onClose)
            }
          }
        }
      }
    }
  }
}

/** Which pairing step shows: the camera, a step of the flow, or, once paired, the question about whose settings to keep. */
private data class PairView(val scanning: Boolean, val step: PairStep, val asking: Boolean = false)

/** One step of pairing. [onScan] is null when there's no camera to offer. */
@Composable
private fun PairStepContent(
  step: PairStep,
  cameraNote: String?,
  onEdit: (String) -> Unit,
  onSubmitTyped: () -> Unit,
  onType: () -> Unit,
  onScan: (() -> Unit)?,
  onConfirm: () -> Unit,
  onCancel: () -> Unit,
  onClose: () -> Unit,
) {
  when (step) {
    is PairStep.Start -> {
      step.note?.let { Note(it) }
      StatusWords(SyncWords.BEFORE_SCAN)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton(IphoneSyncWords.TYPE, onType)
        if (onScan != null) OutlinedButton(SyncWords.SCAN, onScan)
      }
    }
    is PairStep.Typing -> {
      (cameraNote ?: step.note)?.let { Note(it) }
      StatusWords(SyncWords.TYPE_NOTE)
      Field(
        value = step.text,
        onValueChange = onEdit,
        label = SyncWords.CODE_LABEL,
        hint = SyncWords.CODE_HINT,
        problem = step.error,
        keyboardType = KeyboardType.Ascii,
        imeAction = ImeAction.Done,
        capitalization = KeyboardCapitalization.Characters,
        autoCorrect = false,
        onAction = onSubmitTyped,
      )
      DialogButtons(SyncWords.NEXT, onConfirm = onSubmitTyped, onDismiss = onCancel, confirmEnabled = step.text.isNotBlank())
      if (onScan != null) LinkButton(IphoneSyncWords.SCAN_INSTEAD, onScan, Modifier.padding(top = 4.dp))
    }
    is PairStep.Confirm -> {
      StatusWords(SyncWords.confirm(step.pcName))
      DialogButtons(SyncWords.PAIR_BUTTON, onConfirm = onConfirm, onDismiss = onCancel)
    }
    is PairStep.Working -> StatusWords(SyncWords.pairing(step.pcName), live = true)
    is PairStep.Done -> {
      StatusWords(SyncWords.paired(step.pcName), live = true)
      PrimaryButton(SyncWords.CLOSE, onClose)
    }
    is PairStep.Problem -> {
      StatusWords(step.words, live = true)
      if (step.words == SyncWords.UNREACHABLE) Note(IphoneSyncWords.LOCAL_NETWORK)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton(SyncWords.TRY_AGAIN, onCancel)
        OutlinedButton(SyncWords.CLOSE, onClose)
      }
    }
  }
}

/** A status line in body words, read out by VoiceOver when [live] and it changes. */
@Composable
internal fun StatusWords(text: String, live: Boolean = true) {
  Words(text, WaypointTheme.type.bodyLarge, if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
}

/** A quieter line under a setting: secondary words. */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) {
  Words(text, WaypointTheme.type.bodyMedium, modifier, color = WaypointTheme.colors.secondaryText)
}
