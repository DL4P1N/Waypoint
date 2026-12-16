package io.github.dl4p1n.waypoint.composeapp.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import io.github.dl4p1n.waypoint.composeapp.settings.ScanProblem
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

/**
 * Pair with your PC's camera: AVFoundation's QR reader in a UIKit view, inside the Compose page (no library; VisionKit's
 * DataScannerViewController is Swift-only). It asks for the camera the first time (NSCameraUsageDescription), reads
 * the first QR code it sees, stops, and hands its text to [onRead] once. [onCannot] hears NotAllowed when the person
 * said no to the camera, and NoCamera when there's none (the simulator). Nothing is kept or logged: the code's text
 * only goes to the pairing steps.
 */
@Composable
fun QrScannerView(onRead: (String) -> Unit, onCannot: (ScanProblem) -> Unit, modifier: Modifier) {
  val read by rememberUpdatedState(onRead)
  val cannot by rememberUpdatedState(onCannot)
  var allowed by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(Unit) {
    val ok =
      when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
        AVAuthorizationStatusAuthorized -> true
        AVAuthorizationStatusNotDetermined ->
          suspendCancellableCoroutine { asked ->
            AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { granted -> dispatch_async(dispatch_get_main_queue()) { asked.resume(granted) } }
          }
        else -> false
      }
    allowed = ok
    if (!ok) cannot(ScanProblem.NotAllowed)
  }
  if (allowed != true) {
    Box(modifier.background(WaypointTheme.colors.surface))
    return
  }
  val camera = remember { QrCamera { text -> read(text) } }
  DisposableEffect(camera) { onDispose { camera.stop() } }
  if (!camera.ready) {
    LaunchedEffect(camera) { cannot(ScanProblem.NoCamera) }
    Box(modifier.background(WaypointTheme.colors.surface))
    return
  }
  UIKitView(factory = { camera.view }, modifier = modifier, onRelease = { camera.stop() })
}

/** The camera session, its preview, and the QR reader on it. Delivers one code, on the main thread. */
@OptIn(ExperimentalForeignApi::class)
private class QrCamera(private val onRead: (String) -> Unit) {
  private val session = AVCaptureSession()
  /** Start and stop run here, one at a time and in order, so a stop never runs before its start has finished. */
  private val cameraQueue = dispatch_queue_create("waypoint.qr-camera", null)
  /** Set (on the main thread) once the camera should be off; the start checks it again after startRunning returns. */
  @Volatile private var stopped = false
  private var done = false
  private val delegate = QrDelegate { text ->
    if (!done) {
      done = true
      stop()
      onRead(text)
    }
  }
  val ready: Boolean
  val view: UIView by lazy { PreviewView(session) }

  init {
    val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
    val input = device?.let { AVCaptureDeviceInput.deviceInputWithDevice(it, error = null) }
    val output = AVCaptureMetadataOutput()
    ready = input != null && session.canAddInput(input) && session.canAddOutput(output)
    if (ready) {
      session.addInput(input)
      session.addOutput(output)
      output.setMetadataObjectsDelegate(delegate, dispatch_get_main_queue())
      // Only once the output is on the session does it know it can read QR codes.
      output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
      // startRunning blocks while the camera starts, so not on the main thread.
      dispatch_async(cameraQueue) {
        if (!stopped) {
          session.startRunning()
          // stop() may have come while the camera was starting: don't leave it on.
          if (stopped && session.running) session.stopRunning()
        }
      }
    }
  }

  /** Turns the camera off once; later calls (the read, onRelease, onDispose) do nothing. Main thread. */
  fun stop() {
    if (stopped) return
    stopped = true
    dispatch_async(cameraQueue) { if (session.running) session.stopRunning() }
  }
}

/** Hears the codes the camera reads; keeps the first QR code's text. */
private class QrDelegate(private val onText: (String) -> Unit) : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
  override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
    val code = didOutputMetadataObjects.filterIsInstance<AVMetadataMachineReadableCodeObject>().firstOrNull { it.type == AVMetadataObjectTypeQRCode } ?: return
    code.stringValue?.let(onText)
  }
}

/** A view that shows the camera, filling itself, and keeps the preview its size. */
@OptIn(ExperimentalForeignApi::class)
private class PreviewView(session: AVCaptureSession) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
  private val preview = AVCaptureVideoPreviewLayer(session = session)

  init {
    preview.videoGravity = AVLayerVideoGravityResizeAspectFill
    layer.addSublayer(preview)
    clipsToBounds = true
  }

  override fun layoutSubviews() {
    super.layoutSubviews()
    preview.frame = bounds
  }
}
