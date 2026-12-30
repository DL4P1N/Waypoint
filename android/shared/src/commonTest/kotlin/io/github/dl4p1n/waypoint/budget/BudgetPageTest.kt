package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime

/**
 * The reads behind the Budget page, from rows as the phone keeps them. Cases come from the PC's PayEstimateTests.cs,
 * ImportMatchTests.cs, CreditScoreTests.cs, FindAnywhereTests.cs, BillTests.cs and ManualOpControlsTests.cs.
 */
class BudgetPageTest {
  private val zone = TimeZone.of("America/Denver")
  private val today = LocalDate(2026, 11, 2)
  private val paycheck = ScheduleRow(1, "Paycheck", 85000, "10,25", earlierOnWeekend = true)
  private val shifts = listOf(WorkHourRow("Monday", "09:00", "17:00"), WorkHourRow("Wednesday", "09:00", "17:00"))

  private fun read(data: BudgetData, on: LocalDate = today, now: LocalDateTime? = null) = BudgetPage.read(data, on.withDayOfMonth(1), on, zone, now)

  private fun typed(id: Long, title: String, cents: Long, day: LocalDate, category: String? = "Food", canceled: Boolean = false) =
    ExpenseRow(id, title, day.toString(), cents, category, createdAt = "${day}T12:00:00", canceled = canceled, uid = "u$id")

  private fun imported(id: Long, title: String, cents: Long, day: LocalDate, account: String, key: String, createdAt: String = "${day}T12:00:00") =
    ExpenseRow(id, title, day.toString(), cents, "Food", importKey = key, account = account, createdAt = createdAt, uid = "u$id")

  // ---- Pay ----

  private val rate20 = mapOf("hourly_rate" to "20.00")

  @Test
  fun the_pay_line_leads_with_the_next_paycheck_and_where_its_amount_comes_from() {
    val line = read(BudgetData(schedule = listOf(paycheck), workHours = shifts, preferences = rate20)).payLine

    assertTrue(line.startsWith("Next pay: about \$688 on Tue, Nov 10."), line)
    assertTrue(line.contains("How this is worked out: from your shifts at \$20.00 an hour."), line)
    assertTrue(line.contains("Paid on the 10th and 25th of each month."), line)
  }

  @Test
  fun without_an_hourly_rate_the_pay_line_keeps_the_flat_amount_even_with_shifts() {
    // No made-up rate: until one is set under Work hours, each paycheck is the amount given (as the PC).
    val page = read(BudgetData(schedule = listOf(paycheck), workHours = shifts))

    assertTrue(page.payLine.startsWith("Next pay: about \$850.00 on Tue, Nov 10."), page.payLine)
    assertFalse(page.payLine.contains("How this is worked out"))
    assertNull(page.payForm!!.hourlyRate)
  }

  @Test
  fun without_shifts_the_pay_line_gives_the_flat_amount() {
    val line = read(BudgetData(schedule = listOf(paycheck))).payLine

    assertTrue(line.startsWith("Next pay: about \$850.00 on Tue, Nov 10."), line)
    assertFalse(line.contains("How this is worked out"))
  }

  @Test
  fun with_no_schedule_it_says_where_to_add_one() {
    val page = read(BudgetData())

    assertEquals(BudgetBook.NO_PAY_SCHEDULE, page.payLine)
    assertNull(page.payForm)
  }

  @Test
  fun the_pay_schedule_form_starts_on_the_saved_schedule() {
    val form = read(BudgetData(schedule = listOf(paycheck), workHours = shifts, preferences = rate20)).payForm!!

    assertEquals("twice_monthly", form.pattern)
    assertEquals(listOf(10, 25), form.days)
    assertEquals(LocalDate(2026, 11, 10), form.next)
    assertEquals(85000L, form.cents)
    assertEquals(0, Decimal.parse("20.00").compareTo(form.hourlyRate!!))
    assertNull(form.calendarThrough)
  }

  @Test
  fun a_monthly_payday_moved_for_a_weekend_still_starts_the_form_on_its_usual_day() {
    // Nov 8, 2026 is a Sunday, so it's paid Friday the 6th, but the schedule is still the 8th.
    val form = read(BudgetData(schedule = listOf(paycheck.copy(days = "8")))).payForm!!

    assertEquals("monthly", form.pattern)
    assertEquals(LocalDate(2026, 11, 8), form.next)
    assertNull(form.hourlyRate)
  }

  @Test
  fun a_payday_on_the_1st_moved_into_the_month_before_starts_the_form_on_the_next_month() {
    // Nov 1, 2026 is a Sunday, so it's paid Friday Oct 30, but the usual date is Nov 1, not Oct 1.
    val form = read(BudgetData(schedule = listOf(paycheck.copy(days = "1"))), LocalDate(2026, 10, 26)).payForm!!

    assertEquals("monthly", form.pattern)
    assertEquals(LocalDate(2026, 11, 1), form.next)
  }

  @Test
  fun an_hourly_rate_from_preferences_is_used_and_a_bad_one_counts_as_none() {
    val data = BudgetData(schedule = listOf(paycheck), workHours = shifts)

    assertTrue(read(data.copy(preferences = mapOf("hourly_rate" to "15.50"))).payLine.contains("from your shifts at \$15.50 an hour"))
    for (bad in listOf("lots", "0", "-3")) {
      val line = read(data.copy(preferences = mapOf("hourly_rate" to bad))).payLine
      assertTrue(line.startsWith("Next pay: about \$850.00 on Tue, Nov 10."), line)
      assertFalse(line.contains("How this is worked out"), line)
    }
  }

  // ---- Safe to spend ----

  @Test
  fun safe_to_spend_spreads_what_is_left_over_the_days_left() {
    // November has 30 days, so on the 2nd there are 29 left: ($300.00 - $10.00) / 29 = $10.00, less $4.00 today.
    val data = BudgetData(
      expenses = listOf(typed(1, "Bluebird Coffee", 1000, today.minusDays(1)), typed(2, "Bluebird Coffee", 400, today)),
      preferences = mapOf("monthly_budget_cents" to "30000"),
    )

    val page = read(data)
    assertEquals(600L, page.safeToSpend)
    assertNull(page.safeToSpendReason)
  }

  @Test
  fun without_a_monthly_budget_there_is_no_safe_to_spend() {
    val page = read(BudgetData(expenses = listOf(typed(1, "Bluebird Coffee", 1000, today))))

    assertNull(page.safeToSpend)
    assertNull(page.safeToSpendReason)
  }

  // ---- Cards and matches ----

  @Test
  fun an_alert_email_after_a_balance_typed_that_day_moves_the_card() {
    val accounts = listOf(
      AccountRow("Maple Card", "Card", 10000, today.toString(), 250000, 9, 3, setAt = "${today}T00:00:00-07:00"),
      AccountRow("Birch Card", "Card", 10000, today.toString(), 80000, 22, 17, setAt = "${today}T23:59:59-07:00"),
    )
    val data = BudgetData(
      accounts = accounts,
      expenses = listOf(
        imported(1, "BLUEBIRD COFFEE", 550, today, "Maple Card", "msg-late", "${today}T10:00:00"),
        imported(2, "SHOP", 700, today, "Maple Card", "Maple Card|$today|SHOP|700|1", "${today}T10:00:00"),
        imported(3, "BLUEBIRD COFFEE", 550, today, "Birch Card", "msg-early", "${today}T10:00:00"),
      ),
    )

    val current = read(data).currentAccounts
    assertEquals(10550L, current.single { it.name == "Maple Card" }.balanceCents)
    assertEquals(10000L, current.single { it.name == "Birch Card" }.balanceCents)
  }

  @Test
  fun a_bank_sync_purchase_on_the_day_a_balance_was_typed_isnt_added_to_it() {
    val accounts = listOf(
      AccountRow("Maple Card", "Card", 20000, today.toString(), 250000, 9, 3, setAt = "${today}T00:00:00-07:00"),
      AccountRow("Birch Card", "Card", 20000, today.toString(), 80000, 22, 17, setAt = "${today}T00:00:00-07:00"),
    )
    // Bank sync writes the row when it runs, which says nothing of when the card was charged: the balance has it.
    // An alert email's time is real, so one that came after the balance still counts.
    val data = BudgetData(
      accounts = accounts,
      expenses = listOf(
        imported(1, "MEGAMART", 4000, today, "Maple Card", "teller|txn-made-up-7", "${today}T10:00:00"),
        imported(2, "MEGAMART", 4000, today, "Birch Card", "msg-late", "${today}T10:00:00"),
      ),
    )

    val current = read(data).currentAccounts
    assertEquals(20000L, current.single { it.name == "Maple Card" }.balanceCents)
    assertEquals(24000L, current.single { it.name == "Birch Card" }.balanceCents)
  }

  @Test
  fun a_purchase_typed_and_imported_counts_once_and_still_moves_its_card() {
    val data = BudgetData(
      accounts = listOf(AccountRow("Maple Card", "Card", 0, today.minusDays(5).toString(), 100000)),
      expenses = listOf(typed(1, "Pinecrest Grocer", 2000, today), imported(2, "PINECREST GROCER #4", 2000, today, "Maple Card", "msg-1")),
      importMatches = listOf(ImportMatchRow("msg-1", "u1", typed = true)),
    )

    val page = read(data)
    assertEquals(listOf("Pinecrest Grocer"), page.thisMonth.flatMap { it.rows }.map { it.title })
    assertEquals(2000L, page.currentAccounts.single().balanceCents)
  }

  @Test
  fun deleting_a_typed_purchase_lets_the_imported_row_it_matched_count_again() {
    val data = BudgetData(
      expenses = listOf(typed(1, "Pinecrest Grocer", 2000, today, canceled = true), imported(2, "PINECREST GROCER #4", 2000, today, "Maple Card", "msg-1")),
      importMatches = listOf(ImportMatchRow("msg-1", "u1", typed = true)),
    )

    val rows = read(data).thisMonth.flatMap { it.rows }
    assertEquals(listOf("PINECREST GROCER #4"), rows.map { it.title })
    assertEquals("Maple Card", rows.single().source)
  }

  @Test
  fun a_second_copy_of_an_imported_row_counts_neither_in_spending_nor_on_the_card() {
    val data = BudgetData(
      accounts = listOf(AccountRow("Maple Card", "Card", 0, today.minusDays(5).toString(), 100000)),
      expenses = listOf(
        imported(1, "PINECREST GROCER", 2000, today, "Maple Card", "msg-1"),
        imported(2, "PINECREST GROCER", 2000, today, "Maple Card", "Maple Card|$today|PINECREST GROCER|2000|1"),
      ),
      importMatches = listOf(ImportMatchRow("Maple Card|$today|PINECREST GROCER|2000|1", "u1", typed = false)),
    )

    val page = read(data)
    assertEquals(1, page.thisMonth.flatMap { it.rows }.size)
    assertEquals(2000L, page.currentAccounts.single().balanceCents)
  }

  @Test
  fun a_past_month_shows_cards_as_of_its_last_day() {
    val data = BudgetData(
      accounts = listOf(AccountRow("Maple Card", "Card", 5000, "2026-10-20", 100000)),
      expenses = listOf(imported(1, "LANTERN BOOKS", 1500, LocalDate(2026, 10, 25), "Maple Card", "msg-1"), imported(2, "BLUEBIRD", 300, today, "Maple Card", "msg-2")),
      cardPayments = listOf(CardPaymentRow("p1", "Maple Card", "2026-10-28", 2000)),
    )

    val page = BudgetPage.read(data, LocalDate(2026, 10, 1), today, zone)
    assertEquals(listOf(ReportRow("Maple Card", "\$45.00")), page.cardsAtMonthEnd)
    assertEquals(4800L, page.currentAccounts.single().balanceCents)
  }

  // ---- The other parts ----

  @Test
  fun the_credit_score_log_shows_the_newest_six_first() {
    val scores = (1..8).map { CreditScoreRow(it.toLong(), "2026-10-0$it", 700 + it, if (it == 8) "ScoreCheck" else null, if (it == 8) "after a payment" else null, "2026-10-0${it}T09:00:00") }

    val section = read(BudgetData(creditScores = scores)).creditScores
    assertEquals("CREDIT SCORE NOTES", section.title)
    assertEquals(6, section.rows.size)
    assertEquals(ReportRow("Oct 8  ·  ScoreCheck  ·  after a payment", "708"), section.rows[0])
    assertEquals(ReportRow("Oct 7", "707"), section.rows[1])
  }

  @Test
  fun bills_say_how_often_and_when_next() {
    val data = BudgetData(accounts = listOf(AccountRow("Maple Card", "Card", 0, "2026-11-01")), schedule = listOf(ScheduleRow(2, "Internet", -5500, "8"), ScheduleRow(3, "Streaming", -1500, "", pattern = "Weekly", anchor = "2026-11-06", account = "Maple Card")))

    val page = read(data)
    assertEquals(listOf("Internet", "Streaming"), page.bills)
    assertEquals("Internet: \$55.00 on the 8th of each month, next Nov 8\nStreaming: \$15.00 every week on Maple Card, next Nov 6", page.billsLine)
    assertTrue(read(BudgetData()).billsLine.startsWith("There are no bills yet."))
  }

  @Test
  fun the_default_wait_reads_its_preference_and_falls_back_to_48_hours() {
    assertEquals(24, read(BudgetData(preferences = mapOf("wait_hours" to "24"))).defaultWaitHours)
    assertEquals(48, read(BudgetData(preferences = mapOf("wait_hours" to "soon"))).defaultWaitHours)
    assertEquals(48, read(BudgetData()).defaultWaitHours)
  }

  @Test
  fun the_wait_list_is_oldest_first_and_leaves_out_what_was_decided() {
    val waits = listOf(
      WaitRow(1, "Rain jacket", 9000, "2026-11-01T13:30:00"),
      WaitRow(2, "Desk lamp", 4500, "2026-10-30T20:00:00"),
      WaitRow(3, "Board game", 6000, "2026-10-01T10:00:00", decision = "skipped"),
    )

    assertEquals(listOf("Desk lamp", "Rain jacket"), read(BudgetData(waitList = waits)).waitList.map { it.description })
  }

  @Test
  fun read_for_today_with_the_time_says_what_is_ready_by_the_clock() {
    val data = BudgetData(waitList = listOf(WaitRow(1, "Desk lamp", 4500, "2026-10-31T13:00:00")))
    fun waitRows(now: LocalDateTime?) = read(data, now = now).report.single { it.title == "WAIT LIST" }.rows

    assertEquals("Desk lamp", waitRows(null).single().label)
    assertEquals("\$45.00, ready Nov 2, 1:00 PM", waitRows(null).single().value)
    assertEquals("Desk lamp is ready to decide on", waitRows(today.atTime(14, 0)).single().label)
  }

  @Test
  fun read_for_today_adds_today_to_the_net_worth_the_way_the_pc_keeps_it() {
    val data = BudgetData(
      accounts = listOf(AccountRow("Everyday Checking", "Checking", 120000, today.toString())),
      netWorthSnapshots = listOf(NetWorthSnapshotRow("2026-10-31", 100000, 0, "{\"Everyday Checking\":100000}")),
    )

    assertEquals(listOf(LocalDate(2026, 10, 31)), read(data).trend.map { it.day })
    val trend = read(data, now = today.atTime(9, 0)).trend
    assertEquals(listOf(100000L, 120000L), trend.map { it.netCents })
    assertEquals(mapOf("Everyday Checking" to 120000L), trend.last().parts)
    assertEquals(mapOf("Everyday Checking" to 100000L), trend.first().parts)
    // A time from another day isn't today, so nothing is added.
    assertEquals(1, read(data, now = today.minusDays(1).atTime(9, 0)).trend.size)
  }

  @Test
  fun the_savings_goal_reads_its_preferences() {
    val accounts = listOf(AccountRow("Rainy Day Savings", "Savings", 30000, "2026-10-01"))
    val prefs = mapOf("savings_goal_cents" to "50000", "savings_goal_set_on" to "2026-10-01", "savings_goal_start_cents" to "10000", "savings_goal_by" to "")

    val page = read(BudgetData(accounts = accounts, preferences = prefs))
    assertEquals(SavingsGoal(50000, null, LocalDate(2026, 10, 1), 10000), page.savingsGoal)
    assertEquals(20000L, page.goal!!.savedCents)
    assertEquals("Savings goal: \$200.00 of \$500.00, counting from Oct 1. \$300.00 to go.", page.goalLine)
    assertNull(read(BudgetData(preferences = prefs - "savings_goal_set_on")).savingsGoal)
  }

  @Test
  fun the_hero_note_says_what_is_left_this_week_and_month() {
    val data = BudgetData(
      categories = listOf(CategoryRow("Groceries", 30000, "Week"), CategoryRow("Fun", 10000)),
      expenses = listOf(typed(1, "Pinecrest Grocer", 2000, today, "Groceries"), typed(2, "Lantern Books", 2500, today, "Fun")),
    )

    assertEquals("\$50.00 left this week  ·  \$75.00 left this month", read(data).heroNote)
  }
}
