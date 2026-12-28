package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** The PC's CSV reading, checked against what .NET's DateOnly.TryParse and decimal.TryParse give for the same text. */
class StatementCsvTest {
  private val today = LocalDate(2026, 12, 10)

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
    for ((text, date) in cases) assertEquals(LocalDate.parse(date), StatementCsv.readDate(text, today), text)
    for (text in listOf("13/01/2026", "20261209", "13/40/2026", "Total", "10:30", "12/09/2026 at 10:30")) {
      assertNull(StatementCsv.readDate(text, today), text)
    }
  }

  /** The same cases as the PC's CsvDatesTests. */
  @Test
  fun a_time_after_the_date_is_left_out() {
    for (text in listOf("12/27/2026 14:35", "12/27/2026 2:35 PM", "12/27/2026 12:00:00 AM", "2026-12-27 14:35:10", "Dec 27, 2026 2:35pm")) {
      assertEquals(LocalDate(2026, 12, 27), StatementCsv.readDate(text, today), text)
    }
  }

  @Test
  fun a_date_without_a_year_is_last_years_when_this_years_is_far_ahead() {
    val january = LocalDate(2027, 1, 3)
    val cases = mapOf(
      "12/30" to "2026-12-30", "Dec 30" to "2026-12-30", "30-Dec" to "2026-12-30", "12/30 14:35" to "2026-12-30", "1/2" to "2027-01-02",
      "1/10" to "2027-01-10", "1/11" to "2026-01-11", "12/30/26" to "2026-12-30", "12/30/27" to "2027-12-30", "Dec 30, 2027" to "2027-12-30",
    )
    for ((text, date) in cases) assertEquals(LocalDate.parse(date), StatementCsv.readDate(text, january), text)
  }

  /** The same cases as the PC's CsvDatesTests. */
  @Test
  fun february_29_without_a_year_is_that_day_or_nothing_never_the_28th() {
    for (cell in listOf("2/29", "Feb 29", "29-Feb")) {
      assertNull(StatementCsv.readDate(cell, LocalDate(2028, 1, 3)), cell)
      assertEquals(LocalDate(2028, 2, 29), StatementCsv.readDate(cell, LocalDate(2028, 2, 25)), cell)
      assertEquals(LocalDate(2028, 2, 29), StatementCsv.readDate(cell, LocalDate(2029, 1, 10)), cell)
      assertNull(StatementCsv.readDate(cell, LocalDate(2027, 3, 1)), cell)
    }
  }

  /** The same cases as the PC's CsvDatesTests. */
  @Test
  fun a_year_too_long_to_be_one_is_an_unreadable_date_not_a_crash() {
    for (text in listOf("Dec 999999999999", "Dec 9, 999999999999", "999999999999 Dec 9", "Dec 99999", "Dec 9, 10000")) {
      assertNull(StatementCsv.readDate(text, today), text)
    }
  }

  @Test
  fun amounts_read_as_dotnet_reads_them_and_round_halves_to_even() {
    val cases = mapOf(
      "12.34" to 1234L, "-12.34" to -1234L, "(12.34)" to -1234L, "12.34-" to -1234L, "+12.34" to 1234L, " 12.34 " to 1234L,
      "1e3" to 100000L, "1.2E-1" to 12L, "12." to 1200L, "  .5" to 50L, "12.345" to 1234L, "1.005" to 100L, "2.5" to 250L,
      "0.125" to 12L, "1,234.56" to 123456L, "$-5.00" to -500L, "-$5.00" to -500L, "0.015" to 2L, "-0.015" to -2L, "5 -" to -500L,
    )
    for ((text, cents) in cases) assertEquals(cents, StatementCsv.readAmount(text)?.let(StatementCsv::cents), text)
    for (text in listOf("--1", "- 12", "12 34", "0x10", "NaN", "1_000", "(-5)", "-(5)", "")) assertNull(StatementCsv.readAmount(text), text)
  }

  @Test
  fun a_huge_amount_is_an_unreadable_row_not_a_crash() {
    for (text in listOf("1e30", "1E20", "99999999999999999999", "-12345678901234567890.00", "1e2147483647", "1e-2147483647", "(1e40)")) {
      assertNull(StatementCsv.readAmount(text), text)
    }
    val records = StatementCsv.records("Date,Details,Amount\n12/09/2026,Made up shop,1e30\n12/09/2026,Made up cafe,99999999999999999999\n")
    for (record in records.drop(1)) assertEquals(StatementCsv.RowRead.Unreadable, StatementCsv.readRow(record, 0, 2, 1, today, DateOrder.MonthFirst).kind)
    // The biggest amount still read, a trillion dollars, and a tiny one that rounds to nothing.
    assertEquals(100_000_000_000_000L, StatementCsv.readAmount("1000000000000")?.let(StatementCsv::cents))
    assertEquals(0L, StatementCsv.readAmount("1e-20")?.let(StatementCsv::cents))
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
    assertEquals(StatementCsv.RowRead.Unreadable, StatementCsv.readRow(records[1], 0, 2, 1, today, DateOrder.MonthFirst).kind)
  }

  @Test
  fun a_byte_order_mark_is_not_part_of_the_text() {
    val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Date".encodeToByteArray()
    assertEquals("Date", StatementText.decode(bytes))
    assertEquals("Date", StatementText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + byteArrayOf(0x44, 0, 0x61, 0, 0x74, 0, 0x65, 0)))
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
