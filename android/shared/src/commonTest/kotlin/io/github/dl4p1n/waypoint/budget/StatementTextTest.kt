package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals

/** A bank file's bytes read as text the way the PC's File.ReadAllText reads them, by its byte order mark. */
class StatementTextTest {
  private val text = "Date,Description\n12/08/2026,CAFÉ € \uD83D\uDE00"

  @Test
  fun each_byte_order_mark_says_how_the_text_is_written() {
    val utf8 = text.encodeToByteArray()
    assertEquals(text, StatementText.decode(utf8))
    assertEquals(text, StatementText.decode(bytes(0xEF, 0xBB, 0xBF) + utf8))
    assertEquals(text, StatementText.decode(bytes(0xFF, 0xFE) + utf16(text, littleEndian = true)))
    assertEquals(text, StatementText.decode(bytes(0xFE, 0xFF) + utf16(text, littleEndian = false)))
    assertEquals(text, StatementText.decode(bytes(0xFF, 0xFE, 0x00, 0x00) + utf32(text, littleEndian = true)))
    assertEquals(text, StatementText.decode(bytes(0x00, 0x00, 0xFE, 0xFF) + utf32(text, littleEndian = false)))
  }

  @Test
  fun a_broken_end_reads_as_a_replacement_character() {
    assertEquals("A\uFFFD", StatementText.decode(bytes(0xFF, 0xFE, 0x41, 0x00, 0x42)))
    assertEquals("A\uFFFD", StatementText.decode(bytes(0xFF, 0xFE, 0x00, 0x00, 0x41, 0x00, 0x00, 0x00, 0x42)))
    assertEquals("\uFFFD", StatementText.decode(bytes(0xFE, 0xFF, 0xD8, 0x3D)))
  }

  private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

  private fun utf16(text: String, littleEndian: Boolean): ByteArray =
    text.flatMap { c -> val hi = (c.code shr 8).toByte(); val lo = (c.code and 0xFF).toByte(); if (littleEndian) listOf(lo, hi) else listOf(hi, lo) }.toByteArray()

  private fun utf32(text: String, littleEndian: Boolean): ByteArray {
    val points = mutableListOf<Int>()
    var i = 0
    while (i < text.length) {
      val c = text[i]
      if (c.isHighSurrogate()) {
        points += 0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
        i += 2
      } else {
        points += c.code
        i++
      }
    }
    return points.flatMap { p ->
      val big = listOf((p shr 24).toByte(), (p shr 16).toByte(), (p shr 8).toByte(), p.toByte())
      if (littleEndian) big.reversed() else big
    }.toByteArray()
  }
}
