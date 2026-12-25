package io.github.dl4p1n.waypoint.sync

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.oned.Code128Writer
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading a QR code out of a camera frame's brightness values. Every code is made up. */
class QrReaderTest {
  private class Frame(val luma: ByteArray, val width: Int, val height: Int)

  private val dark = 40
  private val light = 215

  private fun frame(width: Int, height: Int, shade: (Int, Int) -> Int) =
    Frame(ByteArray(width * height) { shade(it % width, it / width).toByte() }, width, height)

  private fun code(text: String) = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))

  /** [matrix] in the middle of a frame, each square [pixels] wide, turned by [degrees]. */
  private fun picture(matrix: BitMatrix, degrees: Double = 0.0, pixels: Double = 5.0, width: Int = 640, height: Int = 480, on: Int = dark, off: Int = light): Frame {
    val turn = Math.toRadians(degrees)
    return frame(width, height) { x, y ->
      val dx = x + 0.5 - width / 2.0
      val dy = y + 0.5 - height / 2.0
      val col = Math.floor((dx * cos(turn) + dy * sin(turn)) / pixels + matrix.width / 2.0).toInt()
      val row = Math.floor((dy * cos(turn) - dx * sin(turn)) / pixels + matrix.height / 2.0).toInt()
      if (col in 0 until matrix.width && row in 0 until matrix.height && matrix[col, row]) on else off
    }
  }

  private fun read(frame: Frame) = QrReader.read(frame.luma, frame.width, frame.height)

  @Test
  fun reads_the_pairing_code_turned_any_way() {
    for (degrees in listOf(0.0, 90.0, 180.0, 270.0, 20.0, -35.0)) {
      assertEquals("turned $degrees", PAIRING, read(picture(code(PAIRING), degrees)))
    }
    // A phone held upright, whose frame is taller than it's wide.
    assertEquals(PAIRING, read(picture(code(PAIRING), 90.0, width = 480, height = 640)))
  }

  @Test
  fun reads_a_real_frames_size_with_the_code_far_off() {
    assertEquals(PAIRING, read(picture(code(PAIRING), 90.0, pixels = 4.0, width = 1280, height = 960)))
  }

  @Test
  fun skips_the_padding_at_the_end_of_each_row() {
    val plain = picture(code(PAIRING))
    val stride = plain.width + 64
    // The padding is noise, and the last row stops after its pixels, as cameras send it.
    val padded = Random(7).nextBytes(stride * (plain.height - 1) + plain.width)
    for (row in 0 until plain.height) plain.luma.copyInto(padded, row * stride, row * plain.width, (row + 1) * plain.width)
    assertEquals(PAIRING, QrReader.read(padded, plain.width, plain.height, stride))
  }

  @Test
  fun reads_a_light_code_on_dark() {
    assertEquals(PAIRING, read(picture(code(PAIRING), 20.0, on = light, off = dark)))
  }

  @Test
  fun a_frame_with_no_code_reads_as_nothing() {
    val random = Random(11)
    assertNull(read(frame(640, 480) { _, _ -> light }))
    assertNull(read(frame(640, 480) { x, y -> (x + y) * 255 / 1120 }))
    assertNull(read(frame(640, 480) { _, _ -> random.nextInt(256) }))
  }

  @Test
  fun only_qr_codes_are_read() {
    val bars = Code128Writer().encode("WAYPOINT", BarcodeFormat.CODE_128, 400, 200)
    assertNull(read(picture(bars, pixels = 1.0)))
  }

  @Test
  fun a_code_thats_half_covered_reads_as_nothing() {
    val whole = picture(code(PAIRING))
    assertNull(read(frame(whole.width, whole.height) { x, y -> if (x > whole.width / 2) light else whole.luma[y * whole.width + x].toInt() and 0xff }))
  }

  @Test
  fun a_buffer_too_short_for_its_frame_reads_as_nothing() {
    val whole = picture(code(PAIRING))
    assertNull(QrReader.read(whole.luma.copyOf(whole.luma.size - 1), whole.width, whole.height))
    assertNull(QrReader.read(whole.luma, whole.width, whole.height, rowStride = whole.width - 1))
    assertNull(QrReader.read(ByteArray(0), 0, 0))
  }

  private companion object {
    const val PAIRING =
      "waypoint://pair?v=1&g=EBESExQVFhcYGRobHB0eHw&d=3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b&n=Desk%20PC&f=UALqpJyj85wEmMy_64WYVvPlRF2Kr1Mdvc0E4ShfCqM&k=oKGio6SlpqeoqaqrrK2ur7CxsrO0tba3uLm6u7y9vr8&i=AQIDBAUGBwg&a=192.168.1.20,100.101.102.103&p=5281&e=1796746500"
  }
}
