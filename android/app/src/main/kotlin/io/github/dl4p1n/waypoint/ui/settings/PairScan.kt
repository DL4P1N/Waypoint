package io.github.dl4p1n.waypoint.ui.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.util.Log
import android.util.Size
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.dl4p1n.waypoint.sync.QrReader
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Android's pairing camera adds to the shared words (SyncWords). Plain and kind, no em dashes. */
object ScanWords {
  const val POINT = "Point the camera at the code on your PC. It's in Settings, then Sync, under Pair a phone."
  const val CAMERA = "Camera view"
  const val REFUSED = "Waypoint isn't allowed to use the camera, so type the code instead. You can allow it the next time you choose Scan the code."
  const val BLOCKED = "Waypoint isn't allowed to use the camera, so type the code instead. To scan, open settings, then Permissions, and allow Camera."
  const val BUSY = "Another app is using the camera. Close it and scanning starts by itself."
  const val FAILED = "The camera couldn't start. Choose Cancel, then try again or type the code instead."
}

object ScanTags {
  const val POINT = "scan-point"
  const val NOTE = "scan-note"
  const val CAMERA = "scan-camera"
  const val CANCEL = "scan-cancel"
  const val REFUSED = "scan-refused"
  const val OPEN_SETTINGS = "scan-open-settings"
}

/** The answer when the camera isn't allowed. */
enum class CameraRefusal(val words: String) {
  /** Android asks again the next time Scan the code is tapped. */
  AskAgain(ScanWords.REFUSED),
  /** Android won't ask again, so the app's settings are the way to allow it. */
  Blocked(ScanWords.BLOCKED),
}

/**
 * What a camera prompt that ended without a yes means. Android says it can't ask again both when the camera is blocked
 * and when the prompt was only dismissed (a tap outside it, on Android 11 and later), and nothing tells the two apart.
 * So the first time it's taken as a dismissal, and Scan the code asks again. If that comes back the same, it's blocked.
 */
fun cameraRefusal(mayAskAgain: Boolean, refusedBefore: Boolean): CameraRefusal =
  if (mayAskAgain || !refusedBefore) CameraRefusal.AskAgain else CameraRefusal.Blocked

/** [refusal] is null until the camera is refused, and again once it's allowed. [ask] is only called from Scan the code. */
class CameraAccess(val refusal: CameraRefusal?, val ask: () -> Unit)

fun cameraGranted(context: Context): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun canAskForCamera(activity: Activity?): Boolean = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

fun hasCamera(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

/**
 * Asks for the camera when [CameraAccess.ask] is called, then calls [onAllowed] or [onRefused]. Once allowed it doesn't
 * ask. [isGranted] and [canAskAgain] are the real checks unless a test swaps them.
 */
@Composable
fun rememberCameraAccess(
  onAllowed: () -> Unit,
  onRefused: () -> Unit,
  isGranted: (Context) -> Boolean = ::cameraGranted,
  canAskAgain: (Activity?) -> Boolean = ::canAskForCamera,
): CameraAccess {
  val context = LocalContext.current
  val activity = LocalActivity.current
  var refusal by rememberSaveable { mutableStateOf<CameraRefusal?>(null) }
  var refusedBefore by rememberSaveable { mutableStateOf(false) }
  // Back from the app's settings, where it may have been allowed.
  LifecycleResumeEffect(Unit) {
    if (isGranted(context)) refusal = null
    onPauseOrDispose {}
  }
  val launcher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
      refusal = if (ok) null else cameraRefusal(canAskAgain(activity), refusedBefore)
      refusedBefore = !ok
      if (ok) onAllowed() else onRefused()
    }
  return CameraAccess(refusal, ask = { if (isGranted(context)) onAllowed() else launcher.launch(Manifest.permission.CAMERA) })
}

/** Says the camera isn't allowed, with Open settings when Android won't ask again. */
@Composable
fun CameraRefusedNote(refusal: CameraRefusal?, onOpenSettings: () -> Unit) {
  AppearWith(refusal) { why ->
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(
        why.words,
        style = MaterialTheme.typography.bodyMedium,
        color = WaypointTheme.colors.text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(ScanTags.REFUSED),
      )
      if (why == CameraRefusal.Blocked) SecondaryButton(NearbyWords.OPEN_SETTINGS, onOpenSettings, modifier = Modifier.testTag(ScanTags.OPEN_SETTINGS))
    }
  }
}

/**
 * The scan page under the title: where to find the code, [note] (a code that isn't Waypoint's, or a camera that's
 * busy), the camera, and Cancel. On its side, the camera sits beside the words. Cancel stays on screen at any text
 * size: the words scroll if they need more room than they get.
 */
@Composable
fun PairScanContent(note: String?, onCancel: () -> Unit, modifier: Modifier = Modifier, camera: @Composable () -> Unit) {
  BoxWithConstraints(modifier.fillMaxSize().padding(start = PageMargins.Start, end = PageMargins.End, top = 20.dp, bottom = 16.dp)) {
    val half = maxHeight / 2
    if (maxWidth > maxHeight) {
      Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        CameraFrame(Modifier.weight(1f).fillMaxHeight(), camera)
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          ScanLines(note, Modifier.weight(1f, fill = false))
          CancelButton(onCancel)
        }
      }
    } else {
      Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScanLines(note, Modifier.heightIn(max = half))
        CameraFrame(Modifier.fillMaxWidth().weight(1f), camera)
        CancelButton(onCancel)
      }
    }
  }
}

@Composable
private fun ScanLines(note: String?, modifier: Modifier) {
  Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    // First, so a new note is in view even when the words have to scroll.
    AppearWith(note) {
      Text(
        it,
        style = MaterialTheme.typography.bodyLarge,
        color = WaypointTheme.colors.text,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(ScanTags.NOTE),
      )
    }
    Text(
      ScanWords.POINT,
      style = if (note == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
      color = if (note == null) WaypointTheme.colors.text else WaypointTheme.colors.secondaryText,
      modifier = Modifier.testTag(ScanTags.POINT),
    )
  }
}

@Composable
private fun CameraFrame(modifier: Modifier, camera: @Composable () -> Unit) {
  Box(modifier.border(1.dp, WaypointTheme.colors.rule).padding(1.dp).clipToBounds().semantics { contentDescription = ScanWords.CAMERA }.testTag(ScanTags.CAMERA)) { camera() }
}

@Composable
private fun CancelButton(onCancel: () -> Unit) {
  SecondaryButton(SyncWords.CANCEL, onCancel, modifier = Modifier.testTag(ScanTags.CANCEL))
}

/** What the camera sees. Drawn inside the page (not over it), so it fades and clips with the page. */
@Composable
fun CameraPicture(request: SurfaceRequest?) {
  if (request != null) CameraXViewfinder(request, Modifier.fillMaxSize(), implementationMode = ImplementationMode.EMBEDDED)
}

/** The line for a camera that isn't working, or null while it is, or is about to be. */
fun cameraTrouble(errorCode: Int?): String? =
  when (errorCode) {
    null -> null
    // CameraX tries these again by itself.
    CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> null
    CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> ScanWords.BUSY
    else -> ScanWords.FAILED
  }

/**
 * Runs the camera while [on]: the picture to show, each QR code's text to [onText], and what's wrong, if anything, to
 * [onTrouble]. The camera is let go as soon as [on] is false or the page goes, and while the app is in the background.
 * Frames are read on the phone and dropped, never saved or sent.
 */
@Composable
fun rememberPairCamera(on: Boolean, onText: (String) -> Unit, onTrouble: (String?) -> Unit, onNoCamera: () -> Unit): SurfaceRequest? {
  val context = LocalContext.current
  val view = LocalView.current
  val owner = LocalLifecycleOwner.current
  val text by rememberUpdatedState(onText)
  val trouble by rememberUpdatedState(onTrouble)
  val noCamera by rememberUpdatedState(onNoCamera)
  var request by remember { mutableStateOf<SurfaceRequest?>(null) }
  LaunchedEffect(on, owner) {
    if (!on) return@LaunchedEffect
    try {
      // CameraX insists on the main thread, which its own start can come back off.
      withContext(Dispatchers.Main.immediate) {
        runCamera(context.applicationContext, view, owner, onPicture = { request = it }, onText = { text(it) }, onTrouble = { trouble(it) }, onNoCamera = { noCamera() })
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Waypoint", "The pairing camera couldn't start", e)
      trouble(ScanWords.FAILED)
    } finally {
      request = null
    }
  }
  return request
}

/** One turn of the camera, from start until cancelled. Main thread; only the frames are read off it. */
private suspend fun runCamera(
  context: Context,
  view: View,
  owner: LifecycleOwner,
  onPicture: (SurfaceRequest) -> Unit,
  onText: (String) -> Unit,
  onTrouble: (String?) -> Unit,
  onNoCamera: () -> Unit,
) {
  val provider = ProcessCameraProvider.awaitInstance(context)
  val selector =
    listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).firstOrNull(provider::hasCamera)
      ?: provider.availableCameraInfos.firstOrNull()?.cameraSelector
      ?: return onNoCamera()

  val preview = Preview.Builder().build()
  preview.setSurfaceProvider(onPicture)
  val frames =
    ImageAnalysis.Builder()
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      // The pairing code is dense, and the usual 640 x 480 leaves its squares only a few pixels wide.
      .setResolutionSelector(
        ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
      )
      .build()

  // The screens redraw rather than restart when the phone turns, so the picture has to be told.
  val displays = context.getSystemService(DisplayManager::class.java)
  fun turned() {
    view.display?.let { preview.targetRotation = it.rotation }
  }
  val turns =
    object : DisplayManager.DisplayListener {
      override fun onDisplayAdded(displayId: Int) = Unit

      override fun onDisplayRemoved(displayId: Int) = Unit

      override fun onDisplayChanged(displayId: Int) = turned()
    }
  val state = Observer<CameraState> { onTrouble(cameraTrouble(it.error?.code)) }
  val main = CoroutineScope(currentCoroutineContext())
  try {
    turned()
    displays.registerDisplayListener(turns, null)
    frames.setAnalyzer(oneAtATime(), QrFrames { found -> main.launch { onText(found) } })
    val camera = provider.bindToLifecycle(owner, selector, preview, frames)
    camera.cameraInfo.cameraState.observe(owner, state)
    try {
      awaitCancellation()
    } finally {
      camera.cameraInfo.cameraState.removeObserver(state)
    }
  } finally {
    displays.unregisterDisplayListener(turns)
    frames.clearAnalyzer()
    provider.unbind(preview, frames)
  }
}

private fun oneAtATime(): Executor = Dispatchers.Default.limitedParallelism(1).asExecutor()

/** Reads each frame for a QR code, then lets it go whatever happens. */
internal class QrFrames(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
  private var luma = ByteArray(0)

  override fun analyze(image: ImageProxy) {
    val text =
      image.use { frame ->
        try {
          val plane = frame.planes[0]
          val bytes = plane.buffer
          bytes.rewind()
          if (luma.size != bytes.remaining()) luma = ByteArray(bytes.remaining())
          bytes.get(luma)
          QrReader.read(luma, frame.width, frame.height, plane.rowStride)
        } catch (e: RuntimeException) {
          // The frame was taken back as the camera closed.
          null
        }
      }
    if (text != null) onText(text)
  }
}
