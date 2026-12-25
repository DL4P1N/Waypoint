package io.github.dl4p1n.waypoint.sync

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Finds a QR code in one camera frame, on the phone, with ZXing. Nothing is kept. */
object QrReader {
  private val HINTS = mapOf(DecodeHintType.TRY_HARDER to true)

  /**
   * The text of the QR code in a frame's brightness values, or null when there's none to read. [luma] has [height] rows
   * [rowStride] bytes apart, each starting with [width] pixels; the last row may stop after its pixels, as camera
   * frames' do. A code turned any way reads the same, so the frame's rotation doesn't matter, and light on dark reads too.
   */
  fun read(luma: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
    if (width <= 0 || height <= 0 || rowStride < width || luma.size < rowStride.toLong() * (height - 1) + width) return null
    val frame = PlanarYUVLuminanceSource(luma, rowStride, height, 0, 0, width, height, false)
    return decode(frame) ?: decode(frame.invert())
  }

  private fun decode(frame: LuminanceSource): String? =
    try {
      QRCodeReader().decode(BinaryBitmap(HybridBinarizer(frame)), HINTS).text
    } catch (e: ReaderException) {
      null
    } catch (e: RuntimeException) {
      // A damaged code can trip the reader itself. That's a frame with nothing to read, not a crash.
      null
    }
}
