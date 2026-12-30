package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A bank file's bytes read as text the way the PC's StatementText reads them: by its byte order mark, and without one
 * as UTF-8 when the bytes are, and Windows-1252 otherwise. The same cases as the PC's StatementTextTests.
 */
class StatementTextTest {
  private val text = "Date,Description\n12/08/2026,CAFÉ € \uD83D\uDE00"

  @Test
  fun bytes_that_arent_utf8_are_read_as_windows_1252() {
    val file = StatementText.read("CAF".encodeToByteArray() + bytes(0xC9) + " LUNA ".encodeToByteArray() + bytes(0x96, 0x20, 0x80, 0x35))
    assertEquals("CAF\u00C9 LUNA \u2013 \u20AC5", file.text)
    // How it read before, for the keys rows were kept under then.
    assertEquals("CAF\uFFFD LUNA \uFFFD \uFFFD5", file.before)
    assertEquals(BankFile(text), StatementText.read(text.encodeToByteArray()))
  }

  @Test
  fun every_byte_has_one_reading() {
    val read = StatementText.read(bytes(0xFF) + ByteArray(0x80) { (0x80 + it).toByte() }).text.drop(1)
    assertEquals(
      "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F" +
        "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178",
      read.take(0x20),
    )
    assertEquals((0xA0..0xFF).map { it.toChar() }.joinToString(""), read.drop(0x20))
  }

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
