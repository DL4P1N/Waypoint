package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.datetime.LocalDate

/** The same cases as the PC's CsvShapesTests: the shapes bank and card files come in. Made-up files only. */
class CsvShapesTest {
  private val today = LocalDate(2026, 12, 10)

  private fun card(csv: String) = BankProfiles.use(BankProfiles.NONE) { CardExports.read(csv, today) }

  private fun checking(csv: String) = BankProfiles.use(BankProfiles.NONE) { CheckingExports.read(csv, today).first }

  private fun isChecking(csv: String) = BankProfiles.use(BankProfiles.NONE) { CheckingExports.isChecking(csv) }

  private fun purchases(csv: String) = card(csv).purchases.joinToString("; ") { "${it.date.toString().drop(5)} ${it.description} ${it.amountCents}" }

  private fun rows(csv: String) = checking(csv).joinToString("; ") { "${it.date.toString().drop(5)} ${it.description} ${it.cents}" }

  private fun refused(csv: String): String = assertFailsWith<StatementProblem>(csv) { if (isChecking(csv)) checking(csv) else card(csv) }.message!!

  @Test
  fun separate_columns_for_money_out_and_in() {
    for ((out, into) in listOf("Debit" to "Credit", "Withdrawals" to "Deposits", "Money out" to "Money in", "Debit Amount" to "Credit Amount")) {
      val csv = "Transaction Date,Description,$out,$into\n03/02/2026,PINECREST GROCER,42.18,\n" +
        "03/03/2026,ONLINE PYMT,,100.00\n03/04/2026,PINECREST GROCER RETURN,0.00,5.00\nTotal,,42.18,105.00\n"
      val export = card(csv)
      assertEquals("03-02 PINECREST GROCER 4218; 03-04 PINECREST GROCER RETURN -500", purchases(csv))
      assertEquals(listOf(10000L), export.payments.map { it.amountCents })
      assertEquals(0, export.unreadable)
    }
  }

  @Test
  fun a_minus_in_the_column_itself_changes_nothing_but_a_mix_of_both_is_refused() {
    assertEquals(
      "03-02 CORNER SHOP 1000; 03-03 CORNER SHOP RETURN -200",
      purchases("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,-10.00,\n03/03/2026,CORNER SHOP RETURN,,-2.00\n"),
    )
    assertContains(refused("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,10.00,\n03/03/2026,CORNER SHOP,-2.00,\n"), "both plus and minus")
  }

  @Test
  fun a_row_with_money_both_ways_is_left_out_and_counted() {
    val export = card("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,10.00,3.00\n03/03/2026,CORNER SHOP,4.00,\n")
    assertEquals(1, export.unreadable)
    assertEquals(listOf(400L), export.purchases.map { it.amountCents })
  }

  @Test
  fun a_bank_account_with_its_balance_isnt_read_as_a_card() {
    assertContains(refused("Date,Description,Withdrawals,Deposits,Balance\n03/02/2026,PAYCHECK,,900.00,1000.00\n"), "bank account")
  }

  @Test
  fun lines_about_the_account_before_the_column_names() {
    assertEquals("03-02 CORNER SHOP 1000", purchases("Contoso Card\nAccount ending,0000\n\nTransaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n"))
    val csv = "Northwind Bank\nBeginning balance,\"1,000.00\"\nDate,Details,Amount,Balance\n03/02/2026,CORNER SHOP,-10.00,990.00\n"
    assertEquals(true, isChecking(csv))
    assertEquals("03-02 CORNER SHOP -1000", rows(csv))
  }

  @Test
  fun semicolons_or_tabs_between_cells() {
    for (between in listOf(";", "\t")) {
      val cardFile = "Transaction Date|Description|Amount\n03/02/2026|CORNER SHOP, MAIN ST|10.00\n03/25/2026|CORNER SHOP|\"1,234.50\"\n".replace("|", between)
      assertEquals("03-02 CORNER SHOP, MAIN ST 1000; 03-25 CORNER SHOP 123450", purchases(cardFile))
      assertEquals("03-02 CORNER SHOP -1000", rows("Date|Details|Amount|Balance\n2026-03-02|CORNER SHOP|-10.00|990.00\n".replace("|", between)))
    }
    assertContains(refused("Date;Description;Amount\n03/02/2026;CORNER SHOP;10.00\n"), "day or the month first")
  }

  @Test
  fun dates_with_the_day_first_are_refused_whole() {
    for (late in listOf("31/03/2026", "31.03.2026", "31-03-26")) {
      assertContains(refused("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n$late,CORNER SHOP,10.00\n"), "day first")
      assertContains(refused("Date,Details,Amount,Balance\n$late,CORNER SHOP,-10.00,990.00\n"), "day first")
    }
  }

  @Test
  fun a_comma_for_the_cents_is_refused_not_read_a_hundred_times_over() {
    for (amount in listOf("\"12,34\"", "\"1.234,56\"", "\"-12,5\"")) {
      assertContains(refused("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,$amount\n"), "comma for the cents")
    }
  }

  @Test
  fun amounts_with_signs_and_commas() {
    val cases = mapOf("\$10.00" to 1000L, "\"\$1,234.56\"" to 123456L, "- \$10.00" to -1000L, "10.00-" to -1000L, "(\$10.00)" to -1000L)
    for ((amount, cents) in cases) {
      assertEquals(cents, card("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,50.00\n03/03/2026,CORNER SHOP,$amount\n").purchases[1].amountCents, amount)
    }
  }

  @Test
  fun a_byte_order_mark_and_utf_16() {
    val text = "Transaction Date,Description,Amount\r\n03/02/2026,CAFE,10.00\r\n"
    val utf8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.encodeToByteArray()
    val little = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.flatMap { listOf(it.code.toByte(), 0.toByte()) }.toByteArray()
    val big = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.flatMap { listOf(0.toByte(), it.code.toByte()) }.toByteArray()
    for (bytes in listOf(utf8, little, big)) assertEquals("03-02 CAFE 1000", purchases(StatementText.decode(bytes)))
  }

  @Test
  fun a_total_with_a_date_is_no_purchase() {
    for (words in listOf("Total", "TOTALS:", "Total purchases", "Grand Total", "Total for period")) {
      assertEquals("03-02 SHOP 1000", purchases("Date,Description,Amount\n03/02/2026,SHOP,10.00\n03/31/2026,$words,10.00\n"), words)
    }
    for (name in listOf("TOTAL WINE 123", "Total Fitness", "TOTAL 00123 MADE UP RD", "THE TOTAL LOOK")) {
      assertEquals("03-02 $name 1000", purchases("Date,Description,Amount\n03/02/2026,$name,10.00\n"), name)
    }
  }

  @Test
  fun amounts_with_a_pound_sign_are_plain_numbers() {
    for ((amount, cents) in listOf("£12.50" to 1250L, "£ 1,012.50" to 101250L, "-£12.50" to -1250L, "- £12.50" to -1250L, "£-12.50" to -1250L, "(£12.50)" to -1250L)) {
      assertEquals(cents, StatementCsv.cents(StatementCsv.readAmount(amount)!!), amount)
    }
    assertEquals("03-02 SHOP 1000; 03-03 SHOP -500", purchases("Date,Description,Debit,Credit\n03/02/2026,SHOP,£10.00,\n03/03/2026,SHOP,,£5.00\n"))
    assertEquals("03-02 SHOP 1000", purchases("Date,Description,Amount,Direction\n03/02/2026,SHOP,£10.00,DEBIT\n"))
  }

  @Test
  fun dates_that_can_only_put_the_day_first_are_refused() {
    val march = LocalDate(2026, 3, 15)
    fun read(dates: List<String>, above: String = "") = BankProfiles.use(BankProfiles.NONE) {
      CardExports.read(above + "Transaction Date,Description,Amount\n" + dates.joinToString("") { "$it,CORNER SHOP,4.00\n" }, march)
    }
    for (dates in listOf(
      listOf("01/03/2026", "05/03/2026"),
      listOf("03/01/2026", "11/01/2026", "02/02/2026", "01/03/2026"),
      listOf("01/03/26", "02/02/26", "11/01/26", "03/01/26"),
    )) {
      assertContains(assertFailsWith<StatementProblem> { read(dates) }.message!!, "day first")
    }
    for (stated in listOf("DD/MM/YYYY", "dd-mm-yy")) {
      assertContains(assertFailsWith<StatementProblem> { read(listOf("01/02/2026"), "Dates are $stated\n") }.message!!, "day first")
    }
    // Could be either, or shows the month is first, so it's read month first.
    for (dates in listOf(
      listOf("01/02/2026", "02/02/2026"),
      listOf("03/05/2026", "03/02/2026", "03/09/2026"),
      listOf("03/11/2026", "03/02/2026", "02/12/2026"),
      listOf("12/01/2026", "03/13/2026"),
    )) {
      assertEquals(dates.size, read(dates).purchases.size, dates.toString())
    }
  }

  @Test
  fun a_line_break_inside_quotes_and_a_totals_row() {
    val export = card("Transaction Date,Description,Amount\n03/02/2026,\"CORNER SHOP\nMAIN ST\",10.00\nTotal,,10.00\n,Total,10.00\n")
    assertEquals(listOf(1000L), export.purchases.map { it.amountCents })
    assertEquals(0, export.unreadable)
  }

  @Test
  fun checking_columns_are_found_by_name_when_they_arent_date_details_amount() {
    assertEquals("03-02 CORNER SHOP -1000", rows("Details,Posting Date,Description,Amount,Type,Balance,Check or Slip #\nDEBIT,03/02/2026,CORNER SHOP,-10.00,ACH,990.00,\n"))
    assertEquals("03-02 CORNER SHOP -1000", rows("Date,Details,Reference,Amount,Balance\n03/02/2026,CORNER SHOP,55501,-10.00,990.00\n"))
    assertEquals(
      "03-02 CORNER SHOP -1000; 03-03 PAYCHECK 90000",
      rows("Date,Details,Debit,Credit,Balance\n03/02/2026,CORNER SHOP,10.00,,990.00\n03/03/2026,PAYCHECK,,900.00,1890.00\n"),
    )
    assertContains(refused("Date,Details,Balance,Value\n03/02/2026,CORNER SHOP,990.00,-10.00\n"), "which column")
    assertContains(refused("Date,Details,Debit,Balance\n03/02/2026,CORNER SHOP,10.00,990.00\n"), "which column")
  }

  @Test
  fun amounts_with_no_sign_take_it_from_a_debit_or_credit_column() {
    assertEquals(
      "03-02 CORNER SHOP -1000; 03-03 PAYCHECK 90000",
      rows("Date,Details,Amount,Type,Balance\n03/02/2026,CORNER SHOP,10.00,DEBIT,990.00\n03/03/2026,PAYCHECK,900.00,CREDIT,1890.00\n"),
    )
    assertEquals(
      "03-02 CORNER SHOP 1000; 03-03 CORNER SHOP RETURN -200",
      purchases("Date,Description,Type,Amount\n03/02/2026,CORNER SHOP,DEBIT,10.00\n03/03/2026,CORNER SHOP RETURN,CREDIT,2.00\n"),
    )
  }

  @Test
  fun more_files_that_were_nearly_read_wrongly() {
    assertContains(refused("Date,Details,Reference,Value,Balance\n03/02/2026,CORNER SHOP,55501,-10.00,990.00\n"), "which column")
    assertEquals(
      "03-02 STREAMCO AUTOPAY 1299; 03-03 CORNER SHOP REFUND -999",
      purchases("Transaction Date,Description,Amount\n03/02/2026,STREAMCO AUTOPAY,12.99\n03/03/2026,CORNER SHOP REFUND,-9.99\n"),
    )
    assertContains(refused("Transaction Date,Description,Amount,Debit,Credit,Balance\n03/02/2026,PAYCHECK,900.00,,900.00,1900.00\n"), "bank account export")
    val credits = card("Transaction Date,Description,Direction,Amount\n03/02/2026,ONLINE PAYMENT,CREDIT,150.00\n")
    assertEquals(emptyList(), credits.purchases)
    assertEquals(listOf(15000L), credits.payments.map { it.amountCents })
    assertContains(refused("Transaction Date;Description;Amount\n03 / 02 / 2026;CORNER SHOP;10.00\n"), "put the day or the month first")
    assertEquals("03-02 CORNER SHOP 1000", purchases("Transaction Date,Description,Amount\n03 / 02 / 2026,CORNER SHOP,10.00\n"))
  }

  @Test
  fun files_whose_amounts_go_the_other_way_are_refused() {
    val head = "Transaction Date,Description,Amount\n"
    assertContains(refused(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,CORNER CAFE,-4.00\n03/04/2026,BOOKS,-8.00\n"), "money coming in")
    assertContains(refused(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,ONLINE PAYMENT,100.00\n"), "money coming in")
    assertEquals("03-02 CORNER SHOP -1000", purchases(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,ONLINE PAYMENT,-100.00\n"))
    assertContains(refused("Date,Description,Type,Amount\n03/02/2026,A,Sale,10.00\n03/03/2026,B,Sale,4.00\n03/04/2026,C,Sale,8.00\n"), "money coming in")
    assertContains(refused("Date,Details,Amount,Balance\n03/02/2026,CARD PURCHASE CORNER SHOP,10.00,990.00\n03/03/2026,CARD PURCHASE CORNER CAFE,4.00,986.00\n"), "which way")
  }
}
