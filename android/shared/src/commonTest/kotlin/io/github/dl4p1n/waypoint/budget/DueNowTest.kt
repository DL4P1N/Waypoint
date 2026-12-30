package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime

/**
 * Ports the PC's DueNowTests.cs: money due today, or since a balance was set, that no bank has shown paid, and "Can I
 * afford this?" judged against the whole forecast, a card purchase against the autopay that takes it, and a one-off
 * deposit that isn't payday.
 */
class DueNowTest {
  // A Monday. $850 every other week, next on Friday, Jan 8.
  private val today = LocalDate(2026, 12, 28)
  private val zone = TimeZone.of("America/Denver")
  private val paycheck = ScheduledItem("Paycheck", 85000, emptyList(), true, PayPattern.Biweekly, LocalDate(2027, 1, 8))

  private fun checking(cents: Long, setDaysAgo: Int = 0) = BudgetAccount("Northwind Bank checking", AccountKind.Checking, cents, today.minusDays(setDaysAgo.toLong()))

  private fun contoso(cents: Long, setDaysAgo: Int = 8, close: Int? = null, autopay: Int? = 28) =
    BudgetAccount("Contoso Card", AccountKind.Card, cents, today.minusDays(setDaysAgo.toLong()), 1000000, close, autopay)

  private fun rent(day: Int = 28, cents: Long = -120000) = ScheduledItem("Rent", cents, listOf(day), id = 2)

  private fun exported(vararg rows: Pair<Int, Long>) = PaidRows(rows.map { PaidRow(LocalDate(2026, 12, it.first), it.second) }, emptyList(), emptyList(), emptyList())

  private fun owed(marked: List<ScheduledItem>, label: String = "Rent") = marked.single { it.label == label }.owed

  private fun afford(price: Long, checking: BudgetAccount, schedule: List<ScheduledItem>, cards: List<BudgetAccount> = emptyList(), card: String? = null, rows: PaidRows = PaidRows.NONE): AffordAnswer {
    val accounts = DueNow.autopays(today, listOf(checking) + cards, rows)
    return AffordCheck.check(
      AffordRequest(price, today, checking, checking.updatedOn, DueNow.bills(today, schedule, accounts, rows), accounts.filter { it.kind == AccountKind.Card }, cardName = card),
    )
  }

  @Test
  fun a_bill_due_today_is_counted_as_still_to_come_out() {
    val checking = checking(140000, setDaysAgo = 1)
    val schedule = DueNow.bills(today, listOf(paycheck, rent()), listOf(checking), PaidRows.NONE)

    assertEquals(setOf(today), owed(schedule))
    val flows = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, schedule, emptyList())
    assertEquals(CashFlow(today, "Rent", -120000, dueOn = today), flows[0])
    assertEquals(20000L to today, BudgetMath.lowest(140000, flows, today, today))
    assertEquals(20000L, BudgetMath.untilPayday(140000, today, schedule, emptyList()).lowestCents)

    val answer = afford(10000, checking, listOf(paycheck, rent()))
    assertEquals(10000L, answer.lowestCents)
    assertTrue(answer.text.startsWith("No, not comfortably. Checking would go \$50.00 under your \$150.00 checking minimum.\n"), answer.text)
    assertTrue(answer.text.contains("• If you buy it, checking would be about \$100.00 before payday on Jan 8.\n"), answer.text)
    assertTrue(answer.text.contains("• Due today and counted as still to come out: Rent \$1,200.00.\n"), answer.text)
  }

  @Test
  fun a_bill_counts_today_and_since_the_balance_was_set_up_to_three_days_back() {
    // Set days ago, the bill's day, and whether it counts.
    val cases = listOf(
      Triple(0, 28, true), // Today's counts even when the balance was typed today.
      Triple(1, 28, true),
      Triple(1, 27, false), // Due on the day the balance was set, so it's taken to be in it.
      Triple(2, 27, true),
      Triple(2, 25, false), // Due before the balance was set.
      Triple(9, 25, true), // Three days back still counts.
      Triple(9, 24, false), // Four doesn't.
      Triple(1, 29, false), // Tomorrow's is in the forecast as it always was.
    )
    for ((setDaysAgo, billDay, counted) in cases) {
      val schedule = DueNow.bills(today, listOf(paycheck, rent(billDay)), listOf(checking(140000, setDaysAgo)), PaidRows.NONE)

      assertEquals(if (counted) setOf(LocalDate(2026, 12, billDay)) else null, owed(schedule), "$setDaysAgo $billDay")
      assertEquals(if (counted) 20000L else 140000L, BudgetMath.lowest(140000, BudgetMath.flows(today, 0, schedule, emptyList()), today, today).first, "$setDaysAgo $billDay")
    }
  }

  @Test
  fun a_row_of_about_the_amount_out_of_checking_shows_a_bill_paid() {
    val cases = listOf(
      Triple(28, 120000L, true),
      Triple(28, 119900L, true), // Within a dollar.
      Triple(28, 121200L, true), // Within a hundredth of it.
      Triple(28, 118700L, false),
      Triple(25, 120000L, true), // Paid a few days early, before the balance was set.
      Triple(24, 120000L, false),
      Triple(29, 120000L, false), // A row dated after today hasn't happened.
    )
    for ((rowDay, rowCents, paid) in cases) {
      val schedule = DueNow.bills(today, listOf(paycheck, rent()), listOf(checking(140000, setDaysAgo = 1)), exported(rowDay to rowCents))

      assertEquals(paid, owed(schedule) == null, "$rowDay $rowCents")
    }
  }

  @Test
  fun one_row_shows_one_of_two_bills_of_the_same_amount_paid() {
    val bills = listOf(paycheck, rent(cents = -60000), ScheduledItem("Car loan", -60000, listOf(28), id = 3))

    val one = DueNow.bills(today, bills, listOf(checking(200000, setDaysAgo = 1)), exported(28 to 60000L))
    assertNull(owed(one))
    assertEquals(setOf(today), owed(one, "Car loan"))

    val both = DueNow.bills(today, bills, listOf(checking(200000, setDaysAgo = 1)), exported(28 to 60000L, 27 to 60000L))
    assertTrue(both.all { it.owed == null })
  }

  @Test
  fun a_bill_from_before_the_balance_keeps_the_row_that_paid_it() {
    // Rent left on the 26th, before the balance was set on the 27th. Its row is rent's, so the car loan due today is still to come out.
    val accounts = listOf(checking(200000, setDaysAgo = 1))
    val bills = listOf(rent(26, -60000), ScheduledItem("Car loan", -60000, listOf(28), id = 3))
    val apart = DueNow.bills(today, bills, accounts, exported(26 to 60000L))
    assertNull(owed(apart))
    assertEquals(setOf(today), owed(apart, "Car loan"))

    // An older bill with no row of its own doesn't take the one that paid today's.
    val older = listOf(rent(22, -60000), ScheduledItem("Car loan", -60000, listOf(28), id = 3))
    assertTrue(DueNow.bills(today, older, accounts, exported(28 to 60000L)).all { it.owed == null })
    assertTrue(DueNow.bills(today, older, accounts, exported(26 to 60000L)).all { it.owed == null })
  }

  @Test
  fun the_same_money_in_an_export_and_bank_sync_shows_one_bill_paid() {
    val bills = listOf(rent(cents = -60000), ScheduledItem("Car loan", -60000, listOf(28), id = 3))
    val accounts = listOf(checking(200000, setDaysAgo = 1))
    val export = PaidRow(today, 60000)

    val same = DueNow.bills(today, bills, accounts, PaidRows(listOf(export), listOf(PaidRow(today.minusDays(1), 60000)), emptyList(), emptyList()))
    assertEquals(setOf(today), owed(same, "Car loan"))

    // Three days apart they're two payments.
    val apart = DueNow.bills(today, bills, accounts, PaidRows(listOf(export), listOf(PaidRow(today.minusDays(3), 60000)), emptyList(), emptyList()))
    assertTrue(apart.all { it.owed == null })

    val synced = DueNow.bills(today, listOf(rent()), accounts, PaidRows(emptyList(), listOf(PaidRow(today, 120000)), emptyList(), emptyList()))
    assertNull(owed(synced))
  }

  @Test
  fun a_row_that_was_a_transfer_sent_early_doesnt_show_a_bill_paid_too() {
    val transfer = ScheduledItem("Savings transfer", -10000, listOf(30), id = 3, sent = setOf(today.plusDays(2)))
    val water = ScheduledItem("Water", -10000, listOf(28), id = 4)

    val schedule = DueNow.bills(today, listOf(transfer, water), listOf(checking(200000, setDaysAgo = 1)), exported(27 to 10000L))

    assertEquals(setOf(today), owed(schedule, "Water"))
  }

  @Test
  fun income_that_was_due_and_hasnt_arrived_isnt_added() {
    val due = paycheck.copy(anchor = today)
    val schedule = DueNow.bills(today, listOf(due), listOf(checking(40000, setDaysAgo = 1)), PaidRows.NONE)

    assertNull(schedule[0].owed)
    assertEquals(LocalDate(2027, 1, 11), BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, schedule, emptyList())[0].date)
    assertEquals(40000L, BudgetMath.forecast(40000, today, 5, schedule, emptyList()).endCents)
  }

  @Test
  fun an_autopay_counts_until_a_payment_or_a_newer_balance_shows_it() {
    data class Case(val autopayDay: Int, val checkingSetDaysAgo: Int, val cardSetDaysAgo: Int, val paid: Boolean, val counted: Boolean)
    val cases = listOf(
      Case(28, 1, 8, false, true), // Today, no payment seen.
      Case(28, 0, 0, false, true), // Today counts even with both balances set today.
      Case(28, 1, 8, true, false), // The card's payment shows it paid.
      Case(27, 2, 8, false, true), // Yesterday, after both balances.
      Case(27, 1, 8, false, false), // Checking was set that day, so it's in that balance.
      Case(27, 2, 0, false, false), // The card's balance was set since, so it shows the payment.
      Case(24, 9, 9, false, false), // More than three days back.
      Case(29, 1, 8, false, false), // Tomorrow's is the next autopay, as it always was.
    )
    for (case in cases) {
      val rows = if (case.paid) PaidRows(emptyList(), emptyList(), listOf(PaidRow(today.minusDays(1), 43210, "contoso card")), emptyList()) else PaidRows.NONE
      val accounts = DueNow.autopays(today, listOf(checking(140000, case.checkingSetDaysAgo), contoso(50000, case.cardSetDaysAgo, autopay = case.autopayDay)), rows)

      val card = accounts[1]
      assertEquals(if (case.counted) LocalDate(2026, 12, case.autopayDay) else null, card.autopayOwedOn, "$case")
      val first = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, emptyList(), listOf(card))[0]
      val expected = if (case.counted) {
        CashFlow(today, "Contoso Card autopay", -50000, true, dueOn = card.autopayOwedOn)
      } else {
        CashFlow(BudgetMath.nextMonthDay(today.plusDays(1), case.autopayDay), "Contoso Card autopay", -50000, true)
      }
      assertEquals(expected, first, "$case")
    }
  }

  @Test
  fun a_small_payment_made_early_doesnt_hide_the_autopay() {
    for ((daysAgo, cents, counted) in listOf(Triple(2, 5000L, true), Triple(2, 50000L, false), Triple(0, 5000L, false))) {
      val rows = PaidRows(emptyList(), emptyList(), listOf(PaidRow(today.minusDays(daysAgo.toLong()), cents, "Contoso Card")), emptyList())
      val accounts = DueNow.autopays(today, listOf(checking(140000, 1), contoso(50000)), rows)
      assertEquals(if (counted) today else null, accounts[1].autopayOwedOn, "$daysAgo $cents")
    }
  }

  @Test
  fun an_autopay_due_today_takes_nothing_from_a_card_the_bank_owes() {
    val accounts = DueNow.autopays(today, listOf(checking(30000, 1), contoso(-5000)), PaidRows.NONE)

    assertTrue(BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, emptyList(), listOf(accounts[1])).isEmpty())
  }

  @Test
  fun a_bill_on_a_card_due_today_reaches_its_autopay_once() {
    val card = contoso(30000, setDaysAgo = 1, autopay = 10)
    val bills = listOf(ScheduledItem("Streamco", -1500, listOf(28), account = "Contoso Card", id = 3))

    // Not on the card yet, so the Jan 10 autopay takes it with what the card owes, and it never leaves checking by itself.
    val unseen = DueNow.bills(today, bills, listOf(checking(140000), card), PaidRows.NONE)
    val autopay = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, unseen, listOf(card)).single { it.date <= LocalDate(2027, 1, 10) }
    assertEquals(Triple(LocalDate(2027, 1, 10), -31500L, true), Triple(autopay.date, autopay.cents, autopay.isCard))

    // Already among the card's purchases, so its balance has it and it isn't added again.
    val charged = card.copy(balanceCents = 31500)
    val seen = DueNow.bills(today, bills, listOf(checking(140000), charged), PaidRows(emptyList(), emptyList(), emptyList(), listOf(PaidRow(today, 1500, "Contoso Card"))))
    assertNull(owed(seen, "Streamco"))
    assertEquals(-31500L, BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, seen, listOf(charged))[0].cents)

    // A row out of checking says nothing about a card's bill.
    assertEquals(setOf(today), owed(DueNow.bills(today, bills, listOf(checking(140000), card), exported(28 to 1500L)), "Streamco"))
  }

  @Test
  fun an_autopay_after_the_next_takes_the_bills_charged_since() {
    // Closes on the 5th, autopay on the 30th. Dec 30 takes what the card owes. A bill on Jan 4 is on the statement
    // that closes Jan 5, which the Jan 30 autopay pays, and one on Jan 6 waits for February's.
    val card = contoso(30000, close = 5, autopay = 30)
    val bills = listOf(ScheduledItem("Streamco", -1500, listOf(4), account = "Contoso Card"), ScheduledItem("Gym", -3000, listOf(6), account = "Contoso Card"))

    val flows = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, bills, listOf(card))

    assertEquals(listOf(LocalDate(2026, 12, 30) to -30000L, LocalDate(2027, 1, 30) to -1500L), flows.map { it.date to it.cents })
  }

  @Test
  fun a_card_purchase_on_the_next_statement_is_set_against_the_autopay_that_takes_it() {
    // Closes on the 20th, autopay on the 15th: bought today, it's on the statement that closes Jan 20 and leaves
    // checking on Feb 15, past the usual forecast. Three paychecks come first.
    val card = contoso(0, setDaysAgo = 0, close = 20, autopay = 15)
    assertEquals(LocalDate(2027, 2, 15), BudgetMath.autopayFor(card, today, today))
    assertEquals(LocalDate(2027, 1, 15), BudgetMath.autopayFor(card, today))

    val no = afford(500000, checking(70000), listOf(paycheck), listOf(card), "Contoso Card")
    assertEquals(-175000L to true, no.lowestCents to no.underFloor)
    assertTrue(no.text.startsWith("No, not comfortably. Checking would go \$1,900.00 under your \$150.00 checking minimum on Feb 15.\n"), no.text)
    assertTrue(
      no.text.contains("• On Contoso Card it lands on the next statement and comes out with the Feb 15 autopay, and checking would get as low as about -\$1,750.00 on Feb 15.\n"),
      no.text,
    )

    val yes = afford(10000, checking(70000), listOf(paycheck), listOf(card), "Contoso Card")
    assertEquals(315000L to false, yes.lowestCents to yes.underFloor)
    assertTrue(yes.text.startsWith("Yes. Checking stays above your \$150.00 checking minimum.\n"), yes.text)
  }

  @Test
  fun a_card_with_no_autopay_day_has_the_price_counted_as_coming_out_of_checking() {
    val card = contoso(0, setDaysAgo = 0, autopay = null)

    val no = afford(500000, checking(70000), listOf(paycheck), listOf(card), "Contoso Card")
    assertEquals(-430000L to true, no.lowestCents to no.underFloor)
    assertTrue(no.text.startsWith("No, not comfortably. Checking would go \$4,450.00 under your \$150.00 checking minimum.\n"), no.text)
    assertTrue(
      no.text.contains(
        "• On Contoso Card I don't know when it's paid, so it's counted as coming out of checking now. Checking would get as low as about -\$4,300.00. " +
          "Set the card's autopay day under Set a card limit to count it on the right day.\n",
      ),
      no.text,
    )

    assertTrue(afford(10000, checking(70000), listOf(paycheck), listOf(card), "Contoso Card").text.startsWith("Yes."))
  }

  @Test
  fun a_card_purchase_that_fits_says_so_when_checking_dips_before_it_comes_out() {
    val card = contoso(0, setDaysAgo = 0, autopay = 15)

    val answer = afford(10000, checking(130000), listOf(paycheck, rent(1)), listOf(card), "Contoso Card")

    assertFalse(answer.underFloor)
    assertTrue(
      answer.text.startsWith("Yes, but it's tight. Checking already dips to \$100.00 on Jan 1, under your \$150.00 checking minimum, before it comes out.\n"),
      answer.text,
    )
  }

  @Test
  fun a_purchase_is_judged_past_payday_when_the_paycheck_is_already_spoken_for() {
    // Payday is Dec 31 and rent of $1,400 is due Jan 1.
    val schedule = listOf(paycheck.copy(anchor = LocalDate(2026, 12, 31)), rent(1, -140000))

    val fits = afford(20000, checking(80000), schedule)
    assertEquals(5000L to true, fits.lowestCents to fits.underFloor)
    assertTrue(fits.text.startsWith("No, not comfortably. It fits before payday, but checking would go \$100.00 under your \$150.00 checking minimum on Jan 1.\n"), fits.text)
    assertTrue(fits.text.contains("• If you buy it, checking would be about \$600.00 before payday on Dec 31, then about \$50.00 on Jan 1 after Rent.\n"), fits.text)
    assertTrue(fits.text.contains("That assumes these happen: Paycheck \$850.00 expected Dec 31, Rent \$1,400.00 on Jan 1."), fits.text)

    // Checking was heading under without it, so the purchase isn't what's blamed.
    val already = afford(10000, checking(60000), schedule)
    assertEquals(-5000L to true, already.lowestCents to already.underFloor)
    assertTrue(already.text.startsWith("No. Checking already dips to \$50.00 on Jan 1, under your \$150.00 checking minimum, without it.\n"), already.text)

    val under = afford(1000, checking(10000), listOf(paycheck))
    assertTrue(under.text.startsWith("No. Checking is already under your \$150.00 checking minimum without it.\n"), under.text)

    // An ordinary amount still fits.
    assertTrue(afford(5000, checking(80000), schedule).text.startsWith("Yes. Checking stays above your \$150.00 checking minimum.\n"))
  }

  @Test
  fun a_one_off_deposit_is_money_in_on_its_day_and_not_payday() {
    val schedule = listOf(paycheck, rent(1), ScheduledItem("Refund", 2000, emptyList(), pattern = PayPattern.Once, anchor = today.plusDays(1), id = 3))

    val outlook = BudgetMath.untilPayday(130000, today, schedule, emptyList())
    assertEquals(Triple(LocalDate(2027, 1, 8), 12000L, LocalDate(2027, 1, 1)), Triple(outlook.payday!!.date, outlook.lowestCents, outlook.lowestOn))

    val answer = afford(10000, checking(130000), schedule)
    assertEquals(2000L to true, answer.lowestCents to answer.underFloor)
    assertTrue(answer.text.contains("• If you buy it, checking would be about \$20.00 before payday on Jan 8.\n"), answer.text)
    assertTrue(answer.text.contains("Refund \$20.00 expected Dec 29, Rent \$1,200.00 on Jan 1, Paycheck \$850.00 expected Jan 8."), answer.text)

    // With no income that repeats there's no payday, and the deposit still counts on its day.
    val only = BudgetMath.untilPayday(130000, today, schedule.drop(1), emptyList())
    assertNull(only.payday)
    assertEquals(130000L - 120000 + 2000 - 120000, BudgetMath.forecast(130000, today, BudgetMath.FORECAST_DAYS, schedule.drop(1), emptyList()).lowestCents)
  }

  @Test
  fun a_savings_goal_is_paced_by_paychecks_and_not_one_off_deposits() {
    val goal = SavingsGoal(60000, LocalDate(2027, 1, 25), today.minusDays(27), 20000)
    val accounts = listOf(checking(180000), BudgetAccount("Rainy Day Savings", AccountKind.Savings, 20000, today))
    val refund = ScheduledItem("Refund", 2000, emptyList(), pattern = PayPattern.Once, anchor = today.plusDays(2), id = 3)

    // Paychecks on Jan 8 and Jan 22, and the refund isn't a third.
    val status = SavingsPlan.status(goal, accounts, today, listOf(paycheck, refund))
    assertEquals(30000L to LocalDate(2027, 1, 8), status.perPaycheckCents to status.nextPayday)

    // With only one-off income there's no paycheck to pace by, so it's by the month.
    val only = SavingsPlan.status(goal, accounts, today, listOf(refund))
    assertEquals(Triple(null, 60000L, null), Triple(only.perPaycheckCents, only.perMonthCents, only.nextPayday))
  }

  @Test
  fun the_page_says_what_is_due_today_and_where_that_leaves_checking() {
    val checking = checking(140000, setDaysAgo = 1)
    val schedule = DueNow.bills(today, listOf(paycheck, rent()), listOf(checking), PaidRows.NONE)
    fun comingUp(items: List<ScheduledItem>) = BudgetReport.extras(today.atTime(0, 0), emptyList(), items, emptyList()).single { it.title == "COMING UP" }.rows.map { it.label }
    fun section(sections: List<ReportSection>, title: String) = sections.single { it.title == title }.rows

    val sections = BudgetReport.build(today, emptyList(), emptyList(), listOf(checking), schedule)
    assertEquals(
      ReportRow("After what's due today", "\$200.00", false, "Checking drops to \$200.00 after what's due today, under your \$150.00 checking minimum."),
      section(sections, "CHECKING")[1],
    )
    assertEquals(listOf("Paycheck, expected Jan 8", "Lowest before then, Dec 28", "Rent, due today"), section(sections, "UNTIL PAYDAY").map { it.label })
    assertEquals(listOf("Rent, due today", "Paycheck, expected Jan 8"), comingUp(schedule))

    // Under the minimum only once it's out, which is worth a look.
    val low = BudgetReport.build(today, emptyList(), emptyList(), listOf(checking.copy(balanceCents = 130000)), schedule)
    assertTrue(section(low, "CHECKING")[1].flagged)
    assertEquals("Checking drops to \$100.00 after what's due today, under your \$150.00 checking minimum.", section(low, "CHECKING")[1].note)

    // Seen paid, it gives way to next month's, and nothing is left to come out today.
    val paid = DueNow.bills(today, listOf(paycheck, rent()), listOf(checking), exported(28 to 120000L))
    assertEquals(3, section(BudgetReport.build(today, emptyList(), emptyList(), listOf(checking), paid), "CHECKING").size)
    assertEquals(listOf("Paycheck, expected Jan 8", "Rent, Jan 28"), comingUp(paid))

    // One from the day before reads as due then.
    val earlier = DueNow.bills(today, listOf(paycheck, rent(27)), listOf(checking(140000, setDaysAgo = 2)), PaidRows.NONE)
    val page = BudgetReport.build(today, emptyList(), emptyList(), listOf(checking(140000, setDaysAgo = 2)), earlier)
    assertEquals("After what's due by today", section(page, "CHECKING")[1].label)
    assertEquals("Rent, due Dec 27", section(page, "UNTIL PAYDAY").last().label)
  }

  // ---- From the phone's own rows ----

  private val checkingRow = AccountRow("Northwind Bank checking", "Checking", 140000, "2026-12-27", position = 1, id = 1)
  private val cardRow = AccountRow("Contoso Card", "Card", 50000, "2026-12-20", 1000000, 3, 28, position = 2, id = 2)
  private val payRow = ScheduleRow(1, "Paycheck", 85000, "", true, "Biweekly", "2027-01-08")
  private val rentRow = ScheduleRow(2, "Rent", -120000, "28")

  private fun book(data: BudgetData) = BudgetBook(data, zone, null)

  private fun ask(data: BudgetData, cents: Long, card: String? = null) = BudgetOps(data, today, today.atTime(9, 30), zone).checkAffordable(cents, card).text

  @Test
  fun the_budget_counts_rent_due_today_until_checkings_export_shows_it() {
    val before = BudgetData(accounts = listOf(checkingRow), schedule = listOf(payRow, rentRow))

    assertEquals(setOf(today), owed(book(before).forecastSchedule(today)))
    assertTrue(ask(before, 10000).startsWith("No, not comfortably. Checking would go \$50.00 under"))
    val report = book(before).budgetReport(today)
    assertEquals("\$200.00", report.single { it.title == "CHECKING" }.rows.single { it.label == "After what's due today" }.value)
    assertTrue(report.single { it.title == "COMING UP" }.rows.any { it.label == "Rent, due today" })

    // The export brings the row, so checking is down by it and it isn't taken off again.
    val after = before.copy(checkingActivity = listOf(CheckingActivityRow("checking|2026-12-28|OAKHAVEN PROPERTY RENT|-120000|1", "2026-12-28", "OAKHAVEN PROPERTY RENT", -120000, 1)))

    assertNull(owed(book(after).forecastSchedule(today)))
    assertEquals(20000L, book(after).currentAccounts(today).single().balanceCents)
    val answer = ask(after, 4000)
    assertTrue(answer.startsWith("Yes."), answer)
    assertTrue(answer.contains("checking would be about \$160.00 before payday on Jan 8"), answer)
    val page = book(after).budgetReport(today)
    assertTrue(page.single { it.title == "CHECKING" }.rows.none { it.label.startsWith("After") })
    assertTrue(page.single { it.title == "COMING UP" }.rows.any { it.label == "Rent, Jan 28" })
  }

  @Test
  fun an_open_to_do_with_an_amount_that_is_overdue_always_counts() {
    val data = BudgetData(
      accounts = listOf(checkingRow.copy(balanceCents = 200000, updatedOn = "2026-12-28")),
      schedule = listOf(payRow),
      checkingActivity = listOf(CheckingActivityRow("checking|2026-12-26|HARBOR STORAGE 0042|-9000|1", "2026-12-26", "HARBOR STORAGE 0042", -9000, 1)),
      openItems = listOf(OpenItemRow(1, "Pay rent", "Task", "2026-12-20", 120000, "Month/1/"), OpenItemRow(2, "Storage unit", "Task", "2026-12-26", 9000, "Month/1/")),
    )

    val schedule = book(data).forecastSchedule(today)

    // The balance was set today, after both were due: a to-do still open is unpaid whatever the balance says.
    assertEquals(setOf(LocalDate(2026, 12, 20)), owed(schedule, "Pay rent"))
    assertNull(owed(schedule, "Storage unit"))
    val answer = ask(data, 10000)
    assertTrue(answer.contains("• Due and counted as still to come out: Pay rent \$1,200.00 (Dec 20).\n"), answer)
    assertTrue(answer.contains("checking would be about \$700.00 before payday on Jan 8"), answer)
  }

  private fun counted(data: BudgetData, label: String, days: Int) =
    BudgetMath.flows(today, days, book(data).forecastSchedule(today), emptyList()).filter { it.label == label }.map { it.dueOn ?: it.date }

  @Test
  fun a_repeating_to_do_with_an_amount_counts_each_time_it_repeats() {
    val data = BudgetData(
      accounts = listOf(checkingRow.copy(balanceCents = 100000, updatedOn = "2026-12-28")),
      schedule = listOf(payRow),
      openItems = listOf(OpenItemRow(1, "Pay the sitter", "Task", "2027-01-01", 6000, "Week/1/"), OpenItemRow(2, "Piano lessons", "Reminder", "2027-01-05", 8000, "Month/1/5")),
    )

    // $60.00 a week is $300.00 by the end of January, and not $60.00 once.
    assertEquals(listOf(LocalDate(2027, 1, 1), LocalDate(2027, 1, 8), LocalDate(2027, 1, 15), LocalDate(2027, 1, 22), LocalDate(2027, 1, 29)), counted(data, "Pay the sitter", 34))
    assertEquals(listOf(LocalDate(2027, 1, 5), LocalDate(2027, 2, 5)), counted(data, "Piano lessons", 40))
    // $1,000.00, two paychecks, five weeks of the sitter and one piano lesson.
    assertEquals("\$2,320.00", book(data).budgetReport(today).single { it.title == "CHECKING" }.rows.single { it.label == "Projected Feb 1" }.value)
  }

  @Test
  fun an_overdue_repeating_to_do_counts_its_due_day_and_then_from_today_on() {
    val data = BudgetData(
      accounts = listOf(checkingRow.copy(balanceCents = 100000, updatedOn = "2026-12-28")),
      schedule = listOf(payRow),
      openItems = listOf(OpenItemRow(1, "Pay the sitter", "Task", "2026-12-14", 6000, "Week/1/"), OpenItemRow(2, "Trash pickup", "Task", "2026-12-26", 2500, "Week/1/")),
    )

    // The day it has been open since, today's, and each week after. The week missed in between doesn't pile up.
    assertEquals(listOf(today.minusDays(14), today, today.plusDays(7), today.plusDays(14)), counted(data, "Pay the sitter", 15))
    assertEquals(listOf(today.minusDays(2), today.plusDays(5), today.plusDays(12)), counted(data, "Trash pickup", 15))
    assertEquals("\$855.00", book(data).budgetReport(today).single { it.title == "CHECKING" }.rows.single { it.label == "After what's due by today" }.value)
  }

  @Test
  fun a_to_do_moved_off_its_day_repeats_from_its_usual_day_and_a_shopping_item_or_a_note_is_no_bill() {
    val data = BudgetData(
      accounts = listOf(checkingRow.copy(balanceCents = 100000, updatedOn = "2026-12-28")),
      schedule = listOf(payRow),
      openItems = listOf(
        OpenItemRow(1, "Dog walker", "Task", "2027-01-02", 4000, "Week/2/", usualDate = "2026-12-30"),
        OpenItemRow(2, "Dog food", "Shopping", "2026-12-30", 6000, "Week/1/"),
        OpenItemRow(3, "Sitter rates", "Note", "2026-12-30", 6000, "Week/1/"),
      ),
    )

    assertEquals(listOf("Dog walker"), book(data).forecastSchedule(today).filter { it.isBill }.map { it.label })
    assertEquals(listOf(LocalDate(2027, 1, 2), LocalDate(2027, 1, 13), LocalDate(2027, 1, 27)), counted(data, "Dog walker", 34))
  }

  @Test
  fun a_cards_autopay_due_today_counts_until_its_payment_shows() {
    val before = BudgetData(accounts = listOf(checkingRow, cardRow), schedule = listOf(payRow))

    assertEquals(today, book(before).currentAccounts(today).single { it.kind == AccountKind.Card }.autopayOwedOn)
    val answer = ask(before, 80000)
    assertTrue(answer.startsWith("No, not comfortably."), answer)
    assertTrue(answer.contains("• Due today and counted as still to come out: Contoso Card autopay \$500.00.\n"), answer)

    // The payment in checking's export lowers the card and checking once each, and the autopay isn't counted on top.
    val after = before.copy(
      checkingActivity = listOf(CheckingActivityRow("checking|2026-12-28|CONTOSO CARD AUTOPAY|-50000|1", "2026-12-28", "CONTOSO CARD AUTOPAY", -50000, 1)),
      cardPayments = listOf(CardPaymentRow("checking|2026-12-28|CONTOSO CARD AUTOPAY|-50000|1", "Contoso Card", "2026-12-28", 50000, 1)),
    )

    val accounts = book(after).currentAccounts(today)
    assertEquals(Triple(90000L, 0L, null), Triple(accounts[0].balanceCents, accounts[1].balanceCents, accounts[1].autopayOwedOn))
    assertTrue(ask(after, 70000).startsWith("Yes."))

    // A payment to the card says nothing about a bill of the same amount.
    val loan = after.copy(schedule = listOf(payRow, ScheduleRow(3, "Car loan", -50000, "28")))
    assertEquals(setOf(today), owed(book(loan).forecastSchedule(today), "Car loan"))
  }

  @Test
  fun what_bank_sync_saw_waiting_to_leave_shows_a_bill_and_an_autopay_paid() {
    val accounts = listOf(checkingRow.copy(updatedOn = "2026-12-28"), cardRow.copy(balanceCents = 12000, updatedOn = "2026-12-28"))
    val nothing = BudgetData(accounts = accounts, schedule = listOf(payRow, rentRow))
    val waiting = nothing.copy(
      preferences = mapOf(
        BankTransfers.PREFERENCE_KEY to
          """{"through":"2026-12-28","rows":[],"pending":[{"on":"2026-12-28","cents":120000},{"on":"2026-12-28","cents":50000,"card":"Contoso Card"},{"cents":1}]}""",
      ),
    )

    assertEquals(setOf(today), owed(book(nothing).forecastSchedule(today)))
    assertEquals(today, book(nothing).currentAccounts(today)[1].autopayOwedOn)

    assertEquals(listOf(PaidRow(today, 120000), PaidRow(today, 50000, "Contoso Card")), BankTransfers.parse(waiting.preferences[BankTransfers.PREFERENCE_KEY]).pending)
    assertNull(owed(book(waiting).forecastSchedule(today)))
    assertNull(book(waiting).currentAccounts(today)[1].autopayOwedOn)
    assertTrue(BankTransfers.parse("""{"through":"2026-12-28","rows":[]}""").pending.isEmpty())
  }

  @Test
  fun a_bill_charged_to_a_card_today_is_added_to_its_autopay_until_the_card_shows_it() {
    val data = BudgetData(
      accounts = listOf(checkingRow.copy(updatedOn = "2026-12-28"), cardRow.copy(balanceCents = 30000, updatedOn = "2026-12-27", closeDay = null, autopayDay = 10)),
      schedule = listOf(ScheduleRow(3, "Streamco", -1500, "28", account = "Contoso Card")),
    )
    fun autopay(data: BudgetData): Long =
      BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, book(data).forecastSchedule(today), book(data).currentAccounts(today).filter { it.kind == AccountKind.Card })[0].cents

    assertEquals(-31500L, autopay(data))

    // The card's export has the charge now, so the card's balance holds it once.
    val charged = data.copy(expenses = listOf(ExpenseRow(1, "STREAMCO", "2026-12-28", 1500, importKey = "Contoso Card|2026-12-28|STREAMCO|1500", account = "Contoso Card", createdAt = "2026-12-28T12:00:00", uid = "u1")))

    assertEquals(-31500L, autopay(charged))
  }
}
