package io.github.dl4p1n.waypoint.ui.settings

import androidx.camera.core.CameraState
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pairing camera: its frames, what it says when it isn't working, and what it may ask of the phone. */
class PairCameraTest {
  private var closed = 0

  private inline fun <reified T> fake(crossinline answer: (String) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

  private fun frame(width: Int, height: Int, stride: Int, planes: () -> ByteBuffer): ImageProxy =
    fake { name ->
      when (name) {
        "getWidth" -> width
        "getHeight" -> height
        "getPlanes" -> arrayOf(planes().let { bytes -> fake<ImageProxy.PlaneProxy> { if (it == "getRowStride") stride else if (it == "getPixelStride") 1 else bytes } })
        "close" -> { closed++; null }
        else -> error(name)
      }
    }

  @Test
  fun every_frame_is_let_go_with_or_without_a_code() {
    val read = ArrayList<String>()
    val frames = QrFrames { read += it }
    val matrix = QRCodeWriter().encode("made up", BarcodeFormat.QR_CODE, 200, 200)
    val code = ByteBuffer.allocateDirect(216 * 199 + 200)
    for (y in 0 until 200) for (x in 0 until 200) code.put(y * 216 + x, if (matrix[x, y]) 0 else -1)

    frames.analyze(frame(200, 200, 216) { code })
    assertEquals(listOf("made up"), read)
    assertEquals(1, closed)

    frames.analyze(frame(200, 200, 200) { ByteBuffer.allocateDirect(200 * 200) })
    frames.analyze(frame(200, 200, 200) { error("the camera closed") })
    assertEquals(listOf("made up"), read)
    assertEquals(3, closed)
  }

  @Test
  fun a_busy_camera_says_so_and_one_that_retries_says_nothing() {
    assertNull(cameraTrouble(null))
    assertNull(cameraTrouble(CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
    assertEquals(ScanWords.BUSY, cameraTrouble(CameraState.ERROR_CAMERA_IN_USE))
    assertEquals(ScanWords.BUSY, cameraTrouble(CameraState.ERROR_MAX_CAMERAS_IN_USE))
    for (code in listOf(CameraState.ERROR_CAMERA_DISABLED, CameraState.ERROR_CAMERA_FATAL_ERROR, CameraState.ERROR_STREAM_CONFIG, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED)) {
      assertEquals(ScanWords.FAILED, cameraTrouble(code))
    }
  }

  @Test
  fun the_app_installs_on_a_phone_with_no_camera() {
    val manifest = File("src/main/AndroidManifest.xml").readText()
    assertTrue("android.permission.CAMERA" in manifest)
    val features = Regex("<uses-feature\\s[^>]*>").findAll(manifest).map { it.value }.toList()
    // The permission alone would make Android assume the last two are needed.
    for (name in listOf("android.hardware.camera.any", "android.hardware.camera", "android.hardware.camera.autofocus")) {
      val feature = features.single { "android:name=\"$name\"" in it }
      assertTrue(name, "android:required=\"false\"" in feature)
    }
  }

  @Test
  fun nothing_of_googles_scanner_is_left() {
    for (name in listOf("com.google.mlkit.common.MlKitException", "com.google.android.gms.common.api.GoogleApi", "com.google.android.datatransport.Transport")) {
      assertThrows(name, ClassNotFoundException::class.java) { Class.forName(name) }
    }
    assertFalse("play-services" in File("../gradle/libs.versions.toml").readText())
  }
}
