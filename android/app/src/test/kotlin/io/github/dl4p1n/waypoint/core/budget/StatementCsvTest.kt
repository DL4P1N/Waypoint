package io.github.dl4p1n.waypoint.core.budget

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC's CSV reading, checked against what .NET's DateOnly.TryParse and decimal.TryParse give for the same text. */
class StatementCsvTest {
  private val today = LocalDate.of(2026, 12, 10)

  @Test
  fun dates_read_as_dotnet_reads_them_with_the_invariant_culture() {
    val cases = mapOf(
      "12/09/2026" to "2026-12-09", "12/9/2026" to "2026-12-09", "2026-12-09" to "2026-12-09", "12/9/26" to "2026-12-09",
      "12-09-2026" to "2026-12-09", "2026/12/09" to "2026-12-09", "Dec 9, 2026" to "2026-12-09", "9 Dec 2026" to "2026-12-09",
      "December 9 2026" to "2026-12-09", "2026-12-09T00:00:00" to "2026-12-09", "2026-12-09T10:00:00" to "2026-12-09",
      "12.09.2026" to "2026-12-09", " 12/09/2026 " to "2026-12-09", "1/2/03" to "2003-01-02", "12/09" to "2026-12-09",
      "Wed, 09 Dec 2026" to "2026-12-09", "2026-12-9" to "2026-12-09", "9-Dec-2026" to "2026-12-09", "9/12/2026" to "2026-09-12",
      "12/9/49" to "2049-12-09", "12/9/50" to "1950-12-09", "2026-12" to "2026-12-01", "Dec 2026" to "2026-12-01",
    )
    for ((text, date) in cases) assertEquals(text, LocalDate.parse(date), StatementCsv.readDate(text, today))
    for (text in listOf("12/09/2026 10:30", "13/01/2026", "20261209", "12/09/2026 12:00:00 AM", "12/09/2026 00:00", "13/40/2026", "Total")) {
      assertNull(text, StatementCsv.readDate(text, today))
    }
  }

  @Test
  fun amounts_read_as_dotnet_reads_them_and_round_halves_to_even() {
    val cases = mapOf(
      "12.34" to 1234L, "-12.34" to -1234L, "(12.34)" to -1234L, "12.34-" to -1234L, "+12.34" to 1234L, " 12.34 " to 1234L,
      "1e3" to 100000L, "1.2E-1" to 12L, "12." to 1200L, "  .5" to 50L, "12.345" to 1234L, "1.005" to 100L, "2.5" to 250L,
      "0.125" to 12L, "1,234.56" to 123456L, "$-5.00" to -500L, "-$5.00" to -500L, "0.015" to 2L, "-0.015" to -2L, "5 -" to -500L,
    )
    for ((text, cents) in cases) assertEquals(text, cents, StatementCsv.readAmount(text)?.let(StatementCsv::cents))
    for (text in listOf("--1", "- 12", "12 34", "0x10", "NaN", "1_000", "(-5)", "-(5)", "")) assertNull(text, StatementCsv.readAmount(text))
  }

  @Test
  fun quoted_cells_keep_commas_quotes_and_line_breaks() {
    val records = StatementCsv.records("Date,Details,Amount\n03/02/2026,\"A, \"\"quoted\"\" one\",1.00\n03/03/2026,\"Over\ntwo lines\",2.00\n")
    assertEquals(listOf("A, \"quoted\" one"), records[1].cells.subList(1, 2))
    assertEquals("Over\ntwo lines", records[2].cells[1])
    assertFalse(records[2].broken)
  }

  @Test
  fun a_stray_quote_breaks_only_its_own_line() {
    val records = StatementCsv.records("Date,Details,Amount\n03/09/2026,\"STRAY,-1.00\n03/10/2026,NEXT,-2.00\n")
    assertTrue(records[1].broken)
    assertEquals(listOf("03/10/2026", "NEXT", "-2.00"), records[2].cells)
    assertEquals(StatementCsv.RowRead.Unreadable, StatementCsv.readRow(records[1], 0, 2, 1, today).kind)
  }

  @Test
  fun a_byte_order_mark_is_not_part_of_the_text() {
    val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Date".toByteArray()
    assertEquals("Date", StatementText.decode(bytes))
    assertEquals("Date", StatementText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Date".toByteArray(Charsets.UTF_16LE)))
  }

  @Test
  fun checking_purchases_lose_their_wording_and_reference() {
    BankProfiles.use(BankProfiles.NONE) {
      assertEquals("BLUE KETTLE CAFE", CheckingExports.purchaseTitle("CARD PURCHASE 03/01 BLUE KETTLE CAFE REF 1234567890"))
      assertEquals("Tailspin Pay", CheckingExports.purchaseTitle("TAILSPIN PAY PAYMENT TO MADE UP FRIEND"))
      assertTrue(CheckingExports.isChecking("Date,Details,Amount,Balance\n"))
      assertFalse(CheckingExports.isChecking("Transaction Date,Description,Amount\n"))
    }
  }
}
