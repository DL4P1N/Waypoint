package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.PageSwap
import android.content.Context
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
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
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
  val link by app.pairLink.collectAsStateWithLifecycle()
  val nav = LocalAppNav.current
  LaunchedEffect(Unit) {
    flow.open()
    app.scope.launch { app.syncIdentity.openedPairing(System.currentTimeMillis()) }
  }
  LaunchedEffect(link) {
    link?.let {
      app.pairLink.value = null
      flow.scanned(it)
    }
  }
  val nearby = rememberNearbyAccess()
  PageScaffold(title = SyncWords.SECTION) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = PageMargins.Start, end = PageMargins.End, top = 20.dp, bottom = 28.dp)
    ) {
      SyncPairContent(
        step = step,
        onScan = { scan(context, onRead = flow::scanned, onMissing = flow::noScanner) },
        onTypeInstead = flow::typeInstead,
        onEdit = flow::edit,
        onSubmitTyped = flow::submitTyped,
        onConfirm = flow::confirm,
        onCancel = flow::cancel,
        onClose = { nav?.back() },
      )
      // Pairing has started, so say why the phone wants Nearby devices. Pairing by code works either way.
      Appear(step !is PairStep.Working && step !is PairStep.Done) { NearbyNote(nearby.state, nearby.allow, nearby.openSettings) }
    }
  }
}

/**
 * Google's code scanner: it shows its own camera screen, so the app needs no camera permission. Phones without
 * Google Play services can't run it, and type the code instead.
 */
private fun scan(context: Context, onRead: (String) -> Unit, onMissing: () -> Unit) {
  val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
  runCatching {
      GmsBarcodeScanning.getClient(context, options)
        .startScan()
        .addOnSuccessListener { code -> code.rawValue?.let(onRead) }
        .addOnFailureListener { e -> if (!closedByUser(e)) onMissing() }
    }
    .onFailure { onMissing() }
}

/** Closing the scanner, or tapping twice, isn't a missing scanner: the screen just stays as it was. */
private fun closedByUser(e: Exception): Boolean =
  (e as? MlKitException)?.errorCode in setOf(MlKitException.CANCELLED, MlKitException.CODE_SCANNER_CANCELLED, MlKitException.CODE_SCANNER_TASK_IN_PROGRESS)

/** One step of pairing, with the words from docs/design/sync-design.md 6.4. */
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
) {
  // Each step fades up in place of the last; typing in a step just redraws it.
  PageSwap(step, key = { it::class }) { step -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        Words(SyncWords.confirm(step.pcName))
        ButtonPair(SyncWords.PAIR_BUTTON, onConfirm = onConfirm, onDismiss = onCancel, modifier = Modifier.fillMaxWidth().testTag(SyncPairTags.CONFIRM))
      }
      is PairStep.Working -> Words(SyncWords.pairing(step.pcName), live = true)
      is PairStep.Done -> {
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
