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
  fun dates_with_the_day_first_are_read_that_way_whole() {
    // The first row alone would read as March 2nd, though it's February 3rd.
    for (late in listOf("31/03/2026", "31.03.2026", "31-03-26")) {
      assertEquals("02-03 CORNER SHOP 1000; 03-31 CORNER SHOP 1000", purchases("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n$late,CORNER SHOP,10.00\n"))
      assertEquals("03-31 CORNER SHOP -1000", rows("Date,Details,Amount,Balance\n$late,CORNER SHOP,-10.00,990.00\n"))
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
    // One purchase beside one amount with a minus doesn't show which is the purchase, so the file is read as answered.
    for ((amount, cents) in cases) {
      val csv = "Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,50.00\n03/03/2026,CORNER SHOP,$amount\n"
      assertEquals(cents, BankProfiles.use(BankProfiles.NONE) { CardExports.read(csv, today, minus = MinusIs.Refunds) }.purchases[1].amountCents, amount)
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

  private fun dated(dates: List<String>, known: DateOrderKnown = DateOrderKnown(), above: String = "") = BankProfiles.use(BankProfiles.NONE) {
    CardExports.read(above + "Transaction Date,Description,Amount\n" + dates.joinToString("") { "$it,CORNER SHOP,4.00\n" }, LocalDate(2026, 3, 15), known)
      .purchases.joinToString(" ") { it.date.toString() }
  }

  /** Every way an account can be known, so a file that shows its own order is held to it whatever was known. */
  private fun everyKnown() = listOf(
    DateOrderKnown(), DateOrderKnown(DateOrder.MonthFirst), DateOrderKnown(DateOrder.DayFirst), DateOrderKnown(monthFirstRegion = false),
  )

  @Test
  fun a_file_that_shows_which_comes_first_is_read_that_way_whatever_was_known() {
    val cases = listOf(
      Triple(listOf("01/03/2026", "13/02/2026"), DateOrder.DayFirst, "2026-03-01 2026-02-13"),
      Triple(listOf("01.03.26", "28.02.26 14:35"), DateOrder.DayFirst, "2026-03-01 2026-02-28"),
      // A date still to come one way, and none the other.
      Triple(listOf("01/03/2026", "05/03/2026"), DateOrder.DayFirst, "2026-03-01 2026-03-05"),
      Triple(listOf("03/02/2026", "03/09/2026"), DateOrder.MonthFirst, "2026-03-02 2026-03-09"),
      Triple(listOf("02/01/2026", "03/13/2026"), DateOrder.MonthFirst, "2026-02-01 2026-03-13"),
    )
    for ((dates, order, expected) in cases) for (known in everyKnown()) {
      assertEquals(expected, dated(dates, known), dates.toString())
      assertEquals(order, known.settled)
    }
    for ((stated, expected) in listOf("DD/MM/YYYY" to "2026-02-01", "dd-mm-yy" to "2026-02-01", "MM/DD/YYYY" to "2026-01-02", "mm-dd-yy" to "2026-01-02")) {
      for (known in everyKnown()) assertEquals(expected, dated(listOf("01/02/2026"), known, "Dates are $stated\n"), stated)
    }
  }

  @Test
  fun dates_that_read_both_ways_are_asked_about_only_where_the_day_is_written_first() {
    val dates = listOf("02/02/2026", "01/02/2026")
    val asked = assertFailsWith<DateOrderUnclear> { dated(dates, DateOrderKnown(monthFirstRegion = false)) }
    assertEquals(Triple("01/02/2026", LocalDate(2026, 2, 1), LocalDate(2026, 1, 2)), Triple(asked.example, asked.dayFirst, asked.monthFirst))
    assertFailsWith<DateOrderUnclear> { dated(listOf("01/02/2026"), DateOrderKnown(monthFirstRegion = false), "Made on (YYYY-MM-DD) 2026-03-01\n") }

    val unitedStates = DateOrderKnown()
    assertEquals("2026-02-02 2026-01-02", dated(dates, unitedStates))
    assertEquals(null, unitedStates.settled)
    assertEquals("2026-02-02 2026-02-01", dated(dates, DateOrderKnown(DateOrder.DayFirst)))
    assertEquals("2026-02-02 2026-01-02", dated(dates, DateOrderKnown(DateOrder.MonthFirst, monthFirstRegion = false)))
    val answered = DateOrderKnown(monthFirstRegion = false, answer = DateOrder.DayFirst)
    assertEquals("2026-02-02 2026-02-01", dated(dates, answered))
    assertEquals(DateOrder.DayFirst, answered.settled)
    // The same day either way, so there's nothing to ask.
    assertEquals("2026-03-03 2026-02-02", dated(listOf("03/03/2026", "02/02/2026"), DateOrderKnown(monthFirstRegion = false)))
    // Out of order both ways within one month.
    assertEquals(3, dated(listOf("03/11/2026", "03/02/2026", "02/12/2026")).split(' ').size)
  }

  @Test
  fun dates_in_order_only_with_the_day_first_are_never_read_month_first() {
    for (dates in listOf(listOf("03/01/2025", "11/01/2025", "02/02/2025", "01/03/2025"), listOf("01/03/25", "02/02/25", "11/01/25", "03/01/25"))) {
      assertContains(assertFailsWith<StatementProblem> { dated(dates) }.message!!, "the day or the month first")
      assertFailsWith<StatementProblem> { dated(dates, DateOrderKnown(DateOrder.MonthFirst)) }
      assertFailsWith<DateOrderUnclear> { dated(dates, DateOrderKnown(DateOrder.MonthFirst, monthFirstRegion = false)) }
      assertContains(dated(dates, DateOrderKnown(DateOrder.DayFirst)), "2025-01-11")
    }
  }

  @Test
  fun dates_that_cant_be_either_are_refused() {
    // Both ways at once, or the year first: March 2026, not 2001 and 2002.
    for (dates in listOf(listOf("13/02/2026", "02/13/2026"), listOf("26-03-01", "26-03-02"), listOf("25-12-30", "26-01-02"))) {
      for (known in listOf(DateOrderKnown(), DateOrderKnown(DateOrder.MonthFirst), DateOrderKnown(monthFirstRegion = false))) {
        val refused = assertFailsWith<StatementProblem>(dates.toString()) { dated(dates, known) }
        assertEquals(false, refused is DateOrderUnclear)
        assertContains(refused.message!!, "the day or the month first")
      }
    }
  }

  @Test
  fun a_date_with_the_day_first() {
    val today = LocalDate(2027, 1, 3)
    val cases = listOf("30/12" to "2026-12-30", "02/01" to "2027-01-02", "29/2" to null, "01.02.26 10:15" to "2026-02-01", "2026-02-01" to "2026-02-01", "30-Dec" to "2026-12-30")
    for ((cell, expected) in cases) assertEquals(expected, StatementCsv.readDate(cell, today, DateOrder.DayFirst)?.toString(), cell)
  }

  @Test
  fun only_a_region_whose_dates_start_with_the_month_reads_it_first_unasked() {
    for ((pattern, monthFirst) in listOf("M/d/y" to true, "dd/MM/y" to false, "y-MM-dd" to false, "d. M. y" to false)) assertEquals(monthFirst, DateOrders.startsWithMonth(pattern), pattern)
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
    assertContains(refused("Date,Details,Amount,Balance\n03/02/2026,CARD PURCHASE CORNER SHOP,10.00,990.00\n03/03/2026,CARD PURCHASE CORNER CAFE,4.00,986.00\n"), "which way")
  }

  // Until the type column's own words were read, the first file was refused: its plus amounts looked like money coming in.
  @Test
  fun a_type_column_says_which_way_plus_amounts_go() {
    assertEquals("03-02 A 1000; 03-03 B 400; 03-04 C 800", purchases("Date,Description,Type,Amount\n03/02/2026,A,Sale,10.00\n03/03/2026,B,Sale,4.00\n03/04/2026,C,Sale,8.00\n"))
    assertContains(refused("Date,Description,Type,Amount\n03/02/2026,A,Sale,-10.00\n03/03/2026,B,Sale,4.00\n"), "which way the amounts")
  }

  @Test
  fun minus_amounts_that_nothing_explains_are_asked_about_and_read_as_answered() {
    val head = "Transaction Date,Description,Amount\n"
    val files = listOf(
      "03/02/2026,CORNER SHOP,-10.00\n",
      "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,CORNER CAFE,-4.00\n",
      "03/02/2026,A,-10.00\n03/03/2026,B,-4.00\n03/04/2026,C,-8.00\n03/05/2026,D,2.00\n03/06/2026,E,1.00\n",
    )
    for (rows in files) {
      val asked = assertFailsWith<MinusUnclear>(rows) { card(head + rows) }
      assertEquals("-10.00", asked.written)
      assertEquals(MinusIs.Purchases, asked.whenIt(purchase = true))
      assertEquals(MinusIs.Refunds, asked.whenIt(purchase = false))
      BankProfiles.use(BankProfiles.NONE) {
        assertEquals(1000, CardExports.read(head + rows, today, minus = MinusIs.Purchases).purchases[0].amountCents)
        assertEquals(-1000, CardExports.read(head + rows, today, minus = MinusIs.Refunds).purchases[0].amountCents)
      }
    }
    assertEquals("CORNER SHOP, -10.00 on Mar 2. The rest of the file is read the same way.", assertFailsWith<MinusUnclear> { card(head + files[0]) }.describe())

    // Money back that says so, or sits among purchases, or beside a payment to the card, isn't asked about.
    for (rows in listOf(
      "03/02/2026,CORNER SHOP REFUND,-10.00\n",
      "03/02/2026,A,10.00\n03/03/2026,B,4.00\n03/05/2026,CORNER SHOP,-2.00\n",
      "03/02/2026,A,10.00\n03/05/2026,CORNER SHOP,-2.00\n03/06/2026,PAYMENT THANK YOU,-50.00\n",
    )) assertEquals(true, card(head + rows).purchases.any { it.amountCents < 0 }, rows)
  }

  @Test
  fun a_file_with_a_running_balance_is_a_cards_only_when_something_in_it_is() {
    val head = "Date,Description,Amount,Balance\n"
    assertContains(refused(head + "03/02/2026,DEPOSIT,200.00,1200.00\n03/03/2026,INTEREST,1.25,1201.25\n"), "bank account export")
    assertEquals("03-02 CORNER SHOP 1000", purchases(head + "03/02/2026,CORNER SHOP,10.00,110.00\n03/03/2026,PAYMENT THANK YOU,-100.00,10.00\n"))
    assertEquals("03-02 CORNER SHOP 1000", purchases("Date,Description,Type,Amount,Running Total\n03/02/2026,CORNER SHOP,Sale,-10.00,110.00\n"))
  }

  @Test
  fun checking_columns_are_found_by_name_and_the_first_three_only_when_none_is_named() {
    assertEquals("03-02 FEE -400", rows("Date,Reference,Amount,Details,Balance\n03/02/2026,POS,-4.00,FEE,96.00\n"))
    assertEquals("03-02 FEE -400", rows("Date,Details,Original Amount,Amount,Balance\n03/02/2026,FEE,-9.00,-4.00,96.00\n"))
    assertEquals("03-02 FEE -400", rows("Posted,Details,Value,Balance\n03/02/2026,FEE,-4.00,96.00\n"))
    assertContains(refused("Account,Details,Date,Balance\n1234,FEE,03/02/2026,96.00\n"), "which column")

    // As it read before, so a row kept then is still known.
    assertEquals(OldRead(LocalDate(2026, 3, 2), "POS", -400), checking("Date,Reference,Amount,Details,Balance\n03/02/2026,POS,-4.00,FEE,96.00\n").single().old)
  }

  @Test
  fun unsigned_amounts_go_the_way_their_type_says_or_the_file_is_refused() {
    val head = "Date,Details,Type,Amount,Balance\n"
    assertEquals(
      "03-02 RENT -5000; 03-03 CHECK 12 -4000; 03-04 PAY 90000",
      rows(head + "03/02/2026,RENT,Withdrawal,50.00,950.00\n03/03/2026,CHECK 12,Check,40.00,910.00\n03/04/2026,PAY,Deposit,900.00,1810.00\n"),
    )
    assertContains(
      refused(head + "03/02/2026,RENT,Withdrawal,50.00,950.00\n03/03/2026,CASH,ATM,40.00,910.00\n"),
      "The Type column in that file says which way some amounts go and not others",
    )
    // Money in on every row that says anything is how the file read before, so it still does.
    assertEquals("03-03 CASH 4000; 03-04 PAY 90000", rows(head + "03/03/2026,CASH,ATM,40.00,910.00\n03/04/2026,PAY,Deposit,900.00,1810.00\n"))
  }

  @Test
  fun balance_lines_are_passed_over_and_rows_with_no_date_are_counted() {
    val export = card("Transaction Date,Description,Amount\n03/01/2026,Opening balance,100.00\n03/02/2026,CORNER SHOP,10.00\nPending,CORNER CAFE,4.00\n,PIE SHOP,3.00\n03/09/2026,Total due,110.00\n,,\n")
    assertEquals(listOf("CORNER SHOP"), export.purchases.map { it.description })
    assertEquals(2, export.unreadable)
  }

  @Test
  fun dots_between_thousands_are_read_when_the_file_shows_thats_what_they_are() {
    assertEquals("03-02 SOFA 123400; 03-03 PIE 2500", purchases("Transaction Date;Description;Amount\n2026-03-02;SOFA;1.234\n2026-03-03;PIE;25\n"))
    assertEquals("03-02 HOUSE 123456700", purchases("Transaction Date;Description;Amount\n2026-03-02;HOUSE;1.234.567\n"))
    assertEquals("03-02 SOFA 123; 03-03 PIE 2550", purchases("Transaction Date,Description,Amount\n2026-03-02,SOFA,1.234\n2026-03-03,PIE,25.50\n"))
    assertContains(refused("Transaction Date;Description;Amount\n2026-03-02;SOFA;1.234\n"), "thousands or cents")
  }

  @Test
  fun lines_that_end_with_a_carriage_return_alone_are_lines() {
    assertEquals("03-02 CORNER SHOP 1000; 03-03 PIE SHOP 300", purchases("Transaction Date,Description,Amount\r03/02/2026,CORNER SHOP,10.00\r03/03/2026,PIE SHOP,3.00\r"))
  }

  @Test
  fun a_very_long_line_is_read_in_a_moment() {
    // A quote every few characters, which once copied the cell so far each time.
    val line = "ab\"c ".repeat(100_000)
    val took = kotlin.time.measureTime { assertEquals(2, StatementCsv.records("Transaction Date,Description,Amount\n$line\n").size) }
    assertEquals(true, took < kotlin.time.Duration.parse("20s"), "Took $took")
  }

  @Test
  fun a_profile_that_names_no_checking_columns_matches_no_file() {
    val profiles = BankProfiles.parse("""{ "checking": { "csvHeaders": null }, "card": { "paymentDescriptors": null } }""")!!
    BankProfiles.use(profiles) {
      assertEquals(false, CheckingExports.isChecking("Date,Details,Amount,Balance\n03/02/2026,FEE,-4.00,96.00\n"))
      assertEquals(1, CardExports.read("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n", today).purchases.size)
    }
  }
}
