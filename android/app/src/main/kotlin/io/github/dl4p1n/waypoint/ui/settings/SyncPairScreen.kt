package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.PageSwap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.sync.engine.PairStep
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Pair with your PC, opened from Settings, Sync with your PC, or by a pairing link the camera app opened. */
@Serializable data object SyncPair : NavKey

object SyncPairTags {
  const val TEXT = "sync-pair-text"
  const val NOTE = "sync-pair-note"
  const val SCAN = "sync-pair-scan"
  const val TYPE = "sync-pair-type"
  const val CODE = "sync-pair-code"
  const val NEXT = "sync-pair-next"
  const val CONFIRM = "sync-pair-confirm"
  const val CLOSE = "sync-pair-close"
  const val TRY_AGAIN = "sync-pair-try-again"
}

@Composable
fun SyncPairScreen() {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  val flow = app.pairFlow
  val step by flow.step.collectAsStateWithLifecycle()
  val status by app.sync.status.collectAsStateWithLifecycle()
  val link by app.pairLink.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  var scanning by remember { mutableStateOf(false) }
  // What the scan page says: about the last code that couldn't be used, and about the camera itself, which comes first.
  var codeNote by remember { mutableStateOf<String?>(null) }
  var cameraNote by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) {
    flow.open()
    app.scope.launch { app.syncIdentity.openedPairing(System.currentTimeMillis()) }
  }
  LaunchedEffect(link) {
    link?.let {
      app.pairLink.value = null
      scanning = false
      flow.linked(it)
    }
  }
  val nearby = rememberNearbyAccess()
  val access =
    rememberCameraAccess(
      onAllowed = {
        codeNote = null
        cameraNote = null
        scanning = true
      },
      onRefused = flow::typeInstead,
    )
  val picture =
    rememberPairCamera(
      on = scanning,
      // The first code that can be paired with ends the scan; any other says why and the camera keeps looking.
      onText = { text ->
        if (scanning) {
          codeNote = flow.offered(text)
          if (codeNote == null) scanning = false
        }
      },
      onTrouble = { cameraNote = it },
      onNoCamera = {
        scanning = false
        flow.noScanner()
      },
    )
  BackHandler(scanning) { scanning = false }
  PageScaffold(title = SyncWords.SECTION) { padding -> PageSwap(scanning) { scan ->
    if (scan) PairScanContent(cameraNote ?: codeNote, onCancel = { scanning = false }, Modifier.padding(padding)) { CameraPicture(picture) }
    else Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = PageMargins.Start, end = PageMargins.End, top = 20.dp, bottom = 28.dp)
    ) {
      // Refused, the code is typed instead, so the note stands over the box for it.
      CameraRefusedNote(access.refusal.takeIf { step is PairStep.Start || step is PairStep.Typing }) { context.startActivity(appSettingsIntent(context)) }
      SyncPairContent(
        step = step,
        onScan = { if (hasCamera(context)) access.ask() else flow.noScanner() },
        onTypeInstead = flow::typeInstead,
        onEdit = flow::edit,
        onSubmitTyped = flow::submitTyped,
        onConfirm = flow::confirm,
        onCancel = flow::cancel,
        onClose = { nav?.back() },
        settingsQuestion = status.settingsQuestion,
        answering = status.busy,
        onKeepSettings = { fromPc -> app.scope.launch { app.sync.keepSettings(fromPc) } },
      )
      // Pairing has started, so say why the phone wants Nearby devices. Pairing by code works either way.
      Appear(step !is PairStep.Working && step !is PairStep.Done) { NearbyNote(nearby.state, nearby.allow, nearby.openSettings) }
    }
  } }
}

/**
 * One step of pairing, with the words from docs/design/sync-design.md 6.4. Once paired, [settingsQuestion] puts
 * "Which settings do you want to keep?" in place of the closing words until it's answered ([onKeepSettings]); its
 * buttons wait while a sync runs ([answering]).
 */
@Composable
fun SyncPairContent(
  step: PairStep,
  onScan: () -> Unit,
  onTypeInstead: () -> Unit,
  onEdit: (String) -> Unit,
  onSubmitTyped: () -> Unit,
  onConfirm: () -> Unit,
  onCancel: () -> Unit,
  onClose: () -> Unit,
  settingsQuestion: Boolean = false,
  answering: Boolean = false,
  onKeepSettings: (fromPc: Boolean) -> Unit = {},
) {
  // Each step fades up in place of the last; typing in a step just redraws it. The question is a step of its own.
  PageSwap(step to (settingsQuestion && step is PairStep.Done), key = { it.first::class to it.second }) { (step, asking) -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    when (step) {
      is PairStep.Start -> {
        step.note?.let { Note(it, Modifier.testTag(SyncPairTags.NOTE)) }
        Words(SyncWords.BEFORE_SCAN)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          PrimaryButton(SyncWords.SCAN, onScan, modifier = Modifier.testTag(SyncPairTags.SCAN))
          LinkButton(SyncWords.TYPE_INSTEAD, onTypeInstead, modifier = Modifier.testTag(SyncPairTags.TYPE))
        }
      }
      is PairStep.Typing -> {
        step.note?.let { Note(it, Modifier.testTag(SyncPairTags.NOTE)) }
        Words(SyncWords.TYPE_NOTE)
        Text(SyncWords.CODE_LABEL, style = MaterialTheme.typography.labelMedium, color = WaypointTheme.colors.secondaryText)
        WaypointField(
          value = step.text,
          onValueChange = onEdit,
          placeholder = SyncWords.CODE_HINT,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { onSubmitTyped() }),
          modifier = Modifier.fillMaxWidth().testTag(SyncPairTags.CODE),
        )
        AppearWith(step.error) { Words(it, live = true) }
        ButtonPair(SyncWords.NEXT, onConfirm = onSubmitTyped, onDismiss = onCancel, confirmEnabled = step.text.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag(SyncPairTags.NEXT))
      }
      is PairStep.Confirm -> {
        Words(SyncWords.confirm(step.pcName), live = true)
        ButtonPair(SyncWords.PAIR_BUTTON, onConfirm = onConfirm, onDismiss = onCancel, modifier = Modifier.fillMaxWidth().testTag(SyncPairTags.CONFIRM))
      }
      is PairStep.Working -> Words(SyncWords.pairing(step.pcName), live = true)
      is PairStep.Done ->
        if (asking) KeepSettingsQuestion(step.pcName, onKeepSettings, enabled = !answering)
        else {
          Words(SyncWords.paired(step.pcName), live = true)
          PrimaryButton(SyncWords.CLOSE, onClose, modifier = Modifier.testTag(SyncPairTags.CLOSE))
        }
      is PairStep.Problem -> {
        Words(step.words, live = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          PrimaryButton(SyncWords.TRY_AGAIN, onCancel, modifier = Modifier.testTag(SyncPairTags.TRY_AGAIN))
          SecondaryButton(SyncWords.CLOSE, onClose, modifier = Modifier.testTag(SyncPairTags.CLOSE))
        }
      }
    }
  } }
}

@Composable
private fun Words(text: String, live: Boolean = false) {
  Text(
    text,
    style = MaterialTheme.typography.bodyLarge,
    color = WaypointTheme.colors.text,
    modifier = Modifier.testTag(SyncPairTags.TEXT).then(if (live) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
  )
}
