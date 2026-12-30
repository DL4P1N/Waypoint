package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** Ports the pure BudgetMath cases of the PC's BudgetTests.cs, PayScheduleTests.cs, BillTests.cs, FileDropTests.cs and ChatMoneyTests.cs. */
class BudgetMathTest {
  private val today = LocalDate(2026, 11, 2)

  private val paycheck = ScheduledItem("Paycheck", 85000, listOf(10, 25), true)
  private val transfer = ScheduledItem("Savings transfer", -9500, listOf(12, 28))

  private fun card(name: String, balance: Long, limit: Long, close: Int, autopay: Int) =
    BudgetAccount(name, AccountKind.Card, balance, LocalDate(2026, 10, 7), limit, close, autopay)

  private fun contoso(balance: Long = 30000, closeDay: Int? = 10) =
    BudgetAccount("Contoso Card", AccountKind.Card, balance, today, 250000, closeDay, 20)

  // Weekly caps

  @Test
  fun monthly_caps_round_up_to_weekly_dollars() {
    assertEquals(7000L, BudgetMath.weeklyCap(30000))
    assertEquals(3500L, BudgetMath.weeklyCap(15000))
    assertEquals(1200L, BudgetMath.weeklyCap(5000))
    assertEquals(0L, BudgetMath.weeklyCap(0))
  }

  @Test
  fun a_cap_whose_week_is_a_whole_dollar_is_not_rounded_up_another() {
    assertEquals(6600L, BudgetMath.weeklyCap(28600))
    assertEquals(6900L, BudgetMath.weeklyCap(29900))
    assertEquals(65100L, BudgetMath.weeklyCap(282100))
    assertEquals(6700L, BudgetMath.weeklyCap(28601))
  }

  @Test
  fun a_weekly_category_cap_of_22500_is_5200() {
    assertEquals(5200L, BudgetMath.weeklyCap(22500))
  }

  @Test
  fun weeks_run_monday_to_sunday() {
    assertEquals(LocalDate(2026, 10, 26), BudgetMath.weekStart(LocalDate(2026, 11, 1)))
    assertEquals(LocalDate(2026, 11, 2), BudgetMath.weekStart(LocalDate(2026, 11, 2)))
  }

  // Forecast

  @Test
  fun forecast_finds_the_lowest_day_of_a_month() {
    val schedule = listOf(
      ScheduledItem("Paycheck", 85000, listOf(10, 25), true),
      ScheduledItem("Savings", -5000, listOf(11, 26)),
      ScheduledItem("Savings top-up", -50000, listOf(26)),
      ScheduledItem("Contoso Card pay-down", -10000, listOf(31)),
    )

    val forecast = BudgetMath.forecast(50000, LocalDate(2026, 10, 7), 29, schedule,
      listOf(card("Lucerne Card", 8000, 80000, 22, 17), card("Contoso Card", 120000, 250000, 9, 3)))

    assertEquals(22000L, forecast.lowestCents)
    assertEquals(LocalDate(2026, 11, 3), forecast.lowestOn)
    assertEquals(22000L, forecast.endCents)
  }

  @Test
  fun paydays_move_earlier_off_a_weekend() {
    // The 25th of July 2027 is a Sunday, so the check lands Friday the 23rd, and not on Thursday the 22nd.
    val item = listOf(ScheduledItem("Paycheck", 85000, listOf(10, 25), true))
    assertEquals(6000000L, BudgetMath.forecast(6000000, LocalDate.parse("2027-07-22").minusDays(1), 1, item, emptyList()).endCents)
    assertEquals(6085000L, BudgetMath.forecast(6000000, LocalDate.parse("2027-07-23").minusDays(1), 1, item, emptyList()).endCents)
  }

  @Test
  fun live_schedule_forecast_is_unchanged_on_non_holiday_dates() {
    // A Monday, so the window holds two paydays moved for a weekend.
    val start = LocalDate(2026, 1, 5)
    val flows = BudgetMath.flows(start, 36, listOf(paycheck, transfer), emptyList())

    assertEquals(
      listOf(
        LocalDate(2026, 1, 9) to 85000L,
        LocalDate(2026, 1, 12) to -9500L,
        LocalDate(2026, 1, 23) to 85000L,
        LocalDate(2026, 1, 28) to -9500L,
        LocalDate(2026, 2, 10) to 85000L,
      ),
      flows.map { it.date to it.cents },
    )

    val forecast = BudgetMath.forecast(50000, start, 35, listOf(paycheck, transfer), emptyList())
    assertEquals(50000L, forecast.lowestCents)
    assertEquals(50000L + (85000 * 2) - (9500 * 2), forecast.endCents)
  }

  @Test
  fun pay_down_lands_on_the_target_share() {
    assertEquals(50000L, BudgetMath.payDownTo(125000, 250000, Decimal.parse("0.30")))
    assertEquals(100000L, BudgetMath.payDownTo(125000, 250000, Decimal.parse("0.10")))
    assertEquals(0L, BudgetMath.payDownTo(1000, 250000, Decimal.parse("0.10")))
  }

  // Paydays and holidays

  @Test
  fun paydays_move_earlier_for_bank_holidays() {
    val cases = listOf(
      Triple(LocalDate(2026, 11, 11), LocalDate(2026, 11, 10), "Veterans Day, a Wednesday"),
      Triple(LocalDate(2026, 12, 25), LocalDate(2026, 12, 24), "Christmas, a Friday"),
      Triple(LocalDate(2027, 9, 6), LocalDate(2027, 9, 3), "Labor Day, a Monday, so back over the weekend"),
      Triple(LocalDate(2027, 7, 5), LocalDate(2027, 7, 2), "July 4 is a Sunday, observed Monday"),
    )
    for ((nominal, expected, why) in cases) {
      val item = ScheduledItem("Paycheck", 100, listOf(nominal.day), true)
      assertTrue(BankHolidays.isHoliday(nominal), why)
      assertTrue(BudgetMath.falls(item, expected), why)
      assertFalse(BudgetMath.falls(item, nominal), why)
    }
  }

  @Test
  fun items_that_do_not_move_ignore_holidays() {
    assertTrue(BudgetMath.falls(ScheduledItem("Rent", -100, listOf(11)), LocalDate(2026, 11, 11)))
  }

  @Test
  fun biweekly_and_weekly_land_on_their_cycle_and_before_it() {
    val biweekly = ScheduledItem("Paycheck", 85000, emptyList(), true, PayPattern.Biweekly, LocalDate(2026, 11, 5))
    val dates = BudgetMath.flows(today, 40, listOf(biweekly), emptyList()).map { it.date }
    assertEquals(listOf(LocalDate(2026, 11, 5), LocalDate(2026, 11, 19), LocalDate(2026, 12, 3)), dates)

    // Christmas 2026 is a Friday, so that week's pay lands Thursday.
    val weekly = ScheduledItem("Paycheck", 30000, emptyList(), true, PayPattern.Weekly, LocalDate(2026, 11, 27))
    assertTrue(BudgetMath.falls(weekly, LocalDate(2026, 12, 24)))
    assertFalse(BudgetMath.falls(weekly, LocalDate(2026, 12, 25)))
  }

  @Test
  fun calendar_dates_win_while_they_last_then_the_pattern_returns() {
    val dates = listOf(LocalDate(2026, 11, 2), LocalDate(2026, 11, 16), LocalDate(2026, 11, 18))
    val pay = ScheduledItem("Paycheck", 85000, listOf(10, 25), true, dates = dates)

    assertTrue(BudgetMath.falls(pay, LocalDate(2026, 11, 16)))
    assertFalse(BudgetMath.falls(pay, LocalDate(2026, 11, 10)))
    assertTrue(BudgetMath.falls(pay, LocalDate(2026, 11, 25)))
  }

  @Test
  fun a_deposit_matched_before_the_calendar_is_not_counted_again() {
    val pay = ScheduledItem("Paycheck", 85000, listOf(10, 25), true, dates = listOf(LocalDate(2026, 11, 9), LocalDate(2026, 11, 23)))
    val received = listOf(PayDeposit("Paycheck", LocalDate(2026, 11, 7), LocalDate(2026, 11, 7), 85000, false))

    val flows = BudgetMath.flows(LocalDate(2026, 11, 2), 30, listOf(pay), emptyList(), received)

    assertEquals(listOf(LocalDate(2026, 11, 23)), flows.filter { it.cents > 0 }.map { it.date }.take(1))
  }

  @Test
  fun money_received_under_a_name_does_not_hide_a_bill_with_the_same_name() {
    // A $500.00 deposit expected as "Rent" came in early, and a $1,000.00 bill called Rent is due the same day.
    val due = LocalDate(2026, 11, 4)
    val bill = ScheduledItem("Rent", -100000, listOf(4))
    val received = listOf(PayDeposit("Rent", due, today.plusDays(1), 50000, false))

    assertEquals(listOf(CashFlow(due, "Rent", -100000)), BudgetMath.flows(today, 3, listOf(bill), emptyList(), received))
    assertEquals(due, BudgetMath.nextOccurrence(bill, today, received))
  }

  @Test
  fun a_bill_with_a_first_due_date_ahead_is_not_due_before_it() {
    // Added on Monday Nov 2, first due Wednesday Nov 18: the Wednesdays before that aren't charged.
    val first = LocalDate(2026, 11, 18)
    for ((pattern, count) in listOf(PayPattern.Weekly to 3, PayPattern.Biweekly to 2)) {
      val bill = ScheduledItem("Bus pass", -10000, emptyList(), pattern = pattern, anchor = first)
      assertFalse(BudgetMath.falls(bill, LocalDate(2026, 11, 4)))
      assertEquals(first, BudgetMath.nextOccurrence(bill, today))
      val flows = BudgetMath.flows(today, 30, listOf(bill), emptyList())
      assertEquals(first, flows.first().date)
      assertEquals(count, flows.size)
    }
    // Pay schedules are read backwards from their anchor too, for paychecks already received.
    assertTrue(BudgetMath.falls(ScheduledItem("Paycheck", 85000, emptyList(), pattern = PayPattern.Biweekly, anchor = LocalDate(2026, 11, 20)), LocalDate(2026, 11, 6)))
  }

  @Test
  fun one_off_deposits_land_once_and_then_stop() {
    val day = LocalDate(2026, 11, 14)
    val item = ScheduledItem("Refund", 5000, emptyList(), pattern = PayPattern.Once, anchor = day)

    assertEquals(day, BudgetMath.nextOccurrence(item, today))
    assertNull(BudgetMath.nextOccurrence(item, day.plusDays(1)))
  }

  @Test
  fun a_weekly_bill_starts_from_its_next_due_date() {
    val bill = ScheduledItem("Bus pass", -1000, emptyList(), pattern = PayPattern.Weekly, anchor = LocalDate(2026, 11, 4))

    assertEquals(LocalDate(2026, 11, 11), BudgetMath.nextOccurrence(bill, LocalDate(2026, 11, 5)))
  }

  @Test
  fun a_monthly_schedule_reads_its_next_pay_date() {
    assertEquals(LocalDate(2026, 11, 10), BudgetMath.nextOccurrence(paycheck, today))
  }

  @Test
  fun the_next_month_day_comes_around_this_month_or_the_next() {
    assertEquals(LocalDate(2026, 11, 20), BudgetMath.nextMonthDay(today, 20))
    assertEquals(LocalDate(2026, 11, 2), BudgetMath.nextMonthDay(today, 2))
    assertEquals(LocalDate(2026, 12, 1), BudgetMath.nextMonthDay(today, 1))
    assertEquals(LocalDate(2027, 2, 28), BudgetMath.nextMonthDay(LocalDate(2027, 2, 1), 31))
  }

  // Until payday and the lowest point

  @Test
  fun until_payday_lists_bills_before_the_deposit_and_its_low_point() {
    val cards = listOf(BudgetAccount("Contoso Card", AccountKind.Card, 20000, today, autopayDay = 4))

    val outlook = BudgetMath.untilPayday(50000, today, listOf(paycheck, transfer), cards)

    assertEquals(LocalDate(2026, 11, 10), outlook.payday!!.date)
    assertEquals(30000L, outlook.lowestCents)
    assertEquals(LocalDate(2026, 11, 4), outlook.lowestOn)
    assertEquals(listOf("Contoso Card autopay"), outlook.bills.map { it.label })
  }

  @Test
  fun a_card_in_credit_is_never_income_or_the_payday() {
    // A refund left Contoso Card $25.00 in credit. Its autopay on the 5th takes nothing, and pays nothing in.
    val cards = listOf(BudgetAccount("Contoso Card", AccountKind.Card, -2500, today, autopayDay = 5))
    val schedule = listOf(paycheck, ScheduledItem("Rent", -40000, listOf(8)))

    assertEquals(emptyList(), BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, schedule, cards).filter { it.isCard })
    val outlook = BudgetMath.untilPayday(50000, today, schedule, cards)
    assertEquals(LocalDate(2026, 11, 10), outlook.payday!!.date)
    assertEquals(10000L, outlook.lowestCents)
    assertEquals(LocalDate(2026, 11, 8), outlook.lowestOn)
    assertEquals(listOf("Rent"), outlook.bills.map { it.label })

    // A bill charged to it is paid from the credit first.
    val charged = listOf(paycheck, ScheduledItem("Phone", -4000, listOf(3), account = "Contoso Card"))
    assertEquals(listOf(-1500L), BudgetMath.flows(today, 5, charged, cards).map { it.cents })
  }

  @Test
  fun until_payday_and_lowest_ahead_include_bills() {
    val schedule = listOf(paycheck, ScheduledItem("Rent", -40000, listOf(5)))

    val outlook = BudgetMath.untilPayday(50000, today, schedule, emptyList())
    assertEquals(10000L, outlook.lowestCents)
    assertEquals(LocalDate(2026, 11, 5), outlook.lowestOn)
    assertEquals(listOf("Rent"), outlook.bills.map { it.label })

    assertEquals(10000L to LocalDate(2026, 11, 5), BudgetMath.lowestAhead(50000, today, BudgetMath.FORECAST_DAYS, schedule, emptyList()))
  }

  @Test
  fun the_lowest_point_ahead_skips_today() {
    val day = LocalDate(2026, 11, 5)
    val schedule = listOf(ScheduledItem("Paycheck", 85000, listOf(6)), ScheduledItem("Savings", -9500, listOf(12)))

    val low = BudgetMath.lowestAhead(61000, day, 10, schedule, emptyList())

    assertEquals(61000L + 85000 - 9500 to LocalDate(2026, 11, 12), low)
    assertNull(BudgetMath.lowestAhead(61000, day, 10, emptyList(), emptyList()))
  }

  // Bills on a card

  @Test
  fun a_card_bill_reaches_checking_through_the_autopay_for_its_statement() {
    // Contoso Card closes on the 10th and autopays on the 20th. A charge by the 10th makes the Nov 20 autopay,
    // and one after it waits for December's.
    val bills = listOf(
      ScheduledItem("Streamco", -1200, listOf(5), account = "Contoso Card"),
      ScheduledItem("Gym", -3000, listOf(15), account = "Contoso Card"),
    )

    val flows = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, bills, listOf(contoso()))

    val autopay = flows.single()
    assertEquals(LocalDate(2026, 11, 20), autopay.date)
    assertEquals(-31200L, autopay.cents)
    assertTrue(autopay.isCard)
  }

  @Test
  fun a_card_bill_without_a_close_day_counts_until_the_day_before_autopay() {
    val bills = listOf(ScheduledItem("Gym", -3000, listOf(15), account = "Contoso Card"))

    assertEquals(-33000L, BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, bills, listOf(contoso(closeDay = null))).single().cents)
  }

  @Test
  fun a_bill_on_a_card_with_no_autopay_day_counts_against_checking_on_its_due_date() {
    // Nothing says when this card is paid, so its bill can't wait for an autopay that never comes.
    val card = contoso(closeDay = null).copy(autopayDay = null)
    val bills = listOf(ScheduledItem("Streamco", -1500, listOf(8), account = "Contoso Card"))

    val flow = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, bills, listOf(card)).single()
    assertEquals(CashFlow(LocalDate(2026, 11, 8), "Streamco", -1500L), flow)
    assertEquals(48500L to LocalDate(2026, 11, 8), BudgetMath.lowestAhead(50000, today, BudgetMath.FORECAST_DAYS, bills, listOf(card)))
  }

  @Test
  fun a_bill_on_a_card_thats_gone_counts_against_checking() {
    val bills = listOf(ScheduledItem("Gym", -3000, listOf(15), account = "Old card"))

    val flow = BudgetMath.flows(today, BudgetMath.FORECAST_DAYS, bills, emptyList()).single()
    assertEquals("Gym", flow.label)
    assertEquals(-3000L, flow.cents)
  }

  // Matching real deposits

  @Test
  fun a_deposit_still_matches_the_flat_amount_it_was_scheduled_with() {
    // Matching real deposits to paydays goes by the flat amount, so an estimate can't stop one from counting.
    val estimated = paycheck.copy(amounts = mapOf(LocalDate(2026, 11, 10) to 68800L))

    assertEquals(LocalDate(2026, 11, 10), BudgetMath.expectedNear(estimated, LocalDate(2026, 11, 10), 85000))
  }

  @Test
  fun a_short_paycheck_matches_its_estimate_and_isnt_still_expected() {
    // Five 8-hour shifts in the period make the Nov 10 check about $688.00, far under the flat $850.
    val estimated = paycheck.copy(amounts = mapOf(LocalDate(2026, 11, 10) to 68800L))
    val day = LocalDate(2026, 11, 10)

    assertEquals(day, BudgetMath.expectedNear(estimated, day, 57200))

    val deposit = PayDeposit("Paycheck", day, day, 57200, false)
    assertEquals(LocalDate(2026, 11, 25), BudgetMath.nextOccurrence(estimated, day, listOf(deposit)))
  }

  @Test
  fun a_deposit_far_from_both_amounts_or_dates_matches_nothing() {
    assertNull(BudgetMath.expectedNear(paycheck, LocalDate(2026, 11, 10), 20000))
    assertNull(BudgetMath.expectedNear(paycheck, LocalDate(2026, 11, 18), 85000))
  }

  @Test
  fun a_deposit_is_plausibly_the_paycheck_from_half_of_it_to_double() {
    val payday = LocalDate(2026, 11, 10)

    // $640.00 the day before an $850.00 payday: over the 20% a close match allows, and still most of a paycheck.
    assertNull(BudgetMath.expectedNear(paycheck, payday.minusDays(1), 64000))
    assertEquals(payday, BudgetMath.expectedAbout(paycheck, payday.minusDays(1), 64000))
    assertEquals(payday, BudgetMath.expectedAbout(paycheck, payday.minusDays(3), 42500))
    assertEquals(payday, BudgetMath.expectedAbout(paycheck, payday.plusDays(3), 170000))
    assertNull(BudgetMath.expectedAbout(paycheck, payday, 42499))
    assertNull(BudgetMath.expectedAbout(paycheck, payday, 170001))
    assertNull(BudgetMath.expectedAbout(paycheck, payday.minusDays(4), 85000))
    assertNull(BudgetMath.expectedAbout(transfer, LocalDate(2026, 11, 12), 9500))
    assertTrue(BudgetMath.nearPay(paycheck, payday, 70000))
    assertFalse(BudgetMath.nearPay(paycheck, payday, 64000))
  }

  @Test
  fun a_repeating_to_do_comes_on_its_due_day_and_each_repeat_after() {
    val monday = LocalDate(2026, 12, 28)
    val wednesday = LocalDate(2026, 12, 30)
    val every2Weeks = Recurrence(RecurrenceUnit.Week, 2)

    assertEquals(listOf(LocalDate(2027, 1, 1), LocalDate(2027, 1, 8), LocalDate(2027, 1, 15)), BudgetMath.repeatDates(Recurrence(RecurrenceUnit.Week), LocalDate(2027, 1, 1), null, monday).take(3))
    assertEquals(listOf(LocalDate(2027, 1, 5), LocalDate(2027, 2, 5)), BudgetMath.repeatDates(Recurrence(RecurrenceUnit.Month, 1, 5), LocalDate(2027, 1, 5), null, monday).take(2))
    // Moved off its day, it repeats from its usual day, as checking it off does.
    assertEquals(listOf(wednesday.plusDays(3), wednesday.plusDays(14), wednesday.plusDays(28)), BudgetMath.repeatDates(every2Weeks, wednesday.plusDays(3), wednesday, monday).take(3))
    // It looks 400 days ahead, as far as the forecast can, and no further.
    val all = BudgetMath.repeatDates(Recurrence(RecurrenceUnit.Day), monday, null, monday)
    assertEquals(Triple(monday, monday.plusDays(400), 401), Triple(all.first(), all.last(), all.size))
    // Overdue: the due day, then today's on, never the days missed between.
    assertEquals(listOf(monday.minusDays(30), monday, monday.plusDays(1)), BudgetMath.repeatDates(Recurrence(RecurrenceUnit.Day), monday.minusDays(30), null, monday).take(3))
    assertEquals(listOf(monday.minusDays(2), monday.plusDays(5)), BudgetMath.repeatDates(Recurrence(RecurrenceUnit.Week), monday.minusDays(2), null, monday).take(2))
  }
}
