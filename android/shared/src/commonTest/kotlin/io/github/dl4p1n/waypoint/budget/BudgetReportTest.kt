package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Ports the pure BudgetReport cases of the PC's BudgetTests.cs and BudgetPeriodTests.cs. */
class BudgetReportTest {
  private val today = LocalDate(2026, 11, 4)

  private fun card(name: String, balance: Long, limit: Long, close: Int, autopay: Int, alert: Long? = null, updatedOn: LocalDate = LocalDate(2026, 10, 7)) =
    BudgetAccount(name, AccountKind.Card, balance, updatedOn, limit, close, autopay, alert)

  private fun row(date: LocalDate, title: String, cents: Long, category: String, oneOff: Boolean = false, reimbursed: Long = 0) =
    SpendingRow(date, title, cents, category, oneOff, reimbursed)

  private fun section(report: List<ReportSection>, title: String): ReportSection = report.single { it.title == title }

  private fun attentionOf(accounts: List<BudgetAccount>, now: LocalDate = today): List<String> =
    BudgetReport.attention(BudgetReport.build(now, emptyList(), emptyList(), accounts, emptyList()))

  // The report

  @Test
  fun report_flags_what_is_over_and_leaves_out_one_offs_and_repaid_money() {
    val report = BudgetReport.build(
      today,
      listOf(BudgetCategory("Groceries", 22500, BudgetPeriod.Week), BudgetCategory("Shopping", 5000, BudgetPeriod.Week), BudgetCategory("Rides", null, BudgetPeriod.Week)),
      listOf(
        row(today, "Trader Joe's", 8000, "Groceries"),
        row(today, "Gift", 9000, "Shopping", oneOff = true),
        row(today, "Quickride", 2000, "Rides", reimbursed = 2000),
      ),
      listOf(
        BudgetAccount("Checking", AccountKind.Checking, 10000, today),
        card("Contoso Card", 125000, 250000, 9, 3),
        BudgetAccount("Cushion fund", AccountKind.Cushion, 40000, today),
      ),
      emptyList(),
    )

    val week = section(report, "THIS WEEK").rows
    assertEquals("$80.00 of $52.00, $28.00 over", week[0].value)
    assertTrue(week[0].flagged)
    assertFalse(week[1].flagged)
    assertEquals("$0.00", week[2].value)

    val attention = BudgetReport.attention(report)
    assertTrue(attention.any { it.startsWith("Groceries") })
    assertTrue(attention.any { it.startsWith("Contoso Card") })
    assertTrue(attention.any { it.startsWith("Cushion is $") && it.endsWith(" short of $500.00.") })
    assertTrue(attention.contains("Checking is at $100.00, under your $150.00 checking minimum."))
    assertTrue(attention.none { it.contains("checking cushion") || it.contains("like to keep") })
    assertTrue(attention.contains("Groceries is $28.00 over this week's $52.00 budget."))
    assertTrue(attention.contains("Contoso Card is at 50%. Paying $500.00 brings it down to 30%."))

    val net = section(report, "NET WORTH").rows
    assertEquals("-$750.00", net[2].value.replace("$-", "-$"))
  }

  @Test
  fun budget_text_says_budget_and_cushion_rather_than_cap_floor_plan_or_top() {
    val report = BudgetReport.build(
      today,
      listOf(BudgetCategory("Groceries", 22500, BudgetPeriod.Week), BudgetCategory("Wants", 5000)),
      listOf(row(today, "Trader Joe's", 8000, "Groceries"), row(today, "Megamart", 9000, "Wants")),
      listOf(
        BudgetAccount("Checking", AccountKind.Checking, 10000, today),
        card("Contoso Card", 125000, 250000, 9, 3),
        BudgetAccount("Cushion fund", AccountKind.Cushion, 70000, today),
      ),
      emptyList(),
    )
    val text = report.flatMap { it.rows }.joinToString(" ") { "${it.label} ${it.value} ${it.note}" }

    for (word in listOf(" cap", "Cap", "floor", "Floor", " plan", " top")) {
      assertFalse(text.contains(word), "The report says \"$word\"")
    }
    assertTrue(text.contains("Wants is $40.00 over this month's $50.00 budget."))
  }

  @Test
  fun an_over_monthly_cap_needs_attention_and_a_weekly_one_only_on_its_week() {
    val report = BudgetReport.build(
      today,
      listOf(BudgetCategory("Groceries", 22500, BudgetPeriod.Week), BudgetCategory("Wants", 5000)),
      listOf(
        row(LocalDate(2026, 11, 1), "Trader Joe's", 40000, "Groceries"),
        row(LocalDate(2026, 11, 2), "Trader Joe's", 1000, "Groceries"),
        row(today, "Megamart", 6000, "Wants"),
      ),
      emptyList(),
      emptyList(),
    )

    assertEquals(listOf("Groceries"), section(report, "THIS WEEK").rows.map { it.label })
    assertEquals(listOf("Wants"), section(report, "THIS MONTH").rows.map { it.label })
    assertEquals(listOf("Wants is $10.00 over this month's $50.00 budget."), BudgetReport.attention(report))
  }

  @Test
  fun last_month_spending_in_this_week_does_not_count_against_a_month_cap() {
    val report = BudgetReport.build(
      LocalDate(2026, 11, 2),
      listOf(BudgetCategory("Wants", 5000)),
      listOf(row(LocalDate(2026, 10, 31), "Megamart", 9000, "Wants")),
      emptyList(),
      emptyList(),
    )

    assertTrue(BudgetReport.attention(report).isEmpty())
  }

  @Test
  fun net_worth_waits_until_there_is_a_balance() {
    val report = BudgetReport.build(today, emptyList(), emptyList(), emptyList(), emptyList())

    assertTrue(report.none { it.title == "NET WORTH" })
  }

  // Cards

  @Test
  fun the_close_line_reads_naturally_for_today_and_tomorrow() {
    val cases = listOf(4 to "  Closes today", 5 to "  Closes tomorrow", 16 to "  Closes Nov 16, in 12 days")
    for ((closeDay, expected) in cases) {
      val report = BudgetReport.build(today, emptyList(), emptyList(), listOf(card("Contoso Card", 87500, 250000, closeDay, 20)), emptyList())

      assertTrue(section(report, "CARDS").rows.any { it.label == expected }, "Close day $closeDay")
    }
  }

  @Test
  fun pay_down_lines_only_show_when_there_is_something_to_pay() {
    // At 10% already, neither line has anything to say. At 35%, both do.
    val low = BudgetReport.build(today, emptyList(), emptyList(), listOf(card("Lucerne Card", 8000, 80000, 22, 17)), emptyList())
    assertTrue(section(low, "CARDS").rows.none { it.label.contains("Pay") })

    val high = BudgetReport.build(today, emptyList(), emptyList(), listOf(card("Contoso Card", 87500, 250000, 9, 3)), emptyList())
    val labels = section(high, "CARDS").rows.map { it.label.trim() }
    assertTrue(labels.contains("Pay $125.00 to get down to 30%"))
    assertTrue(labels.contains("Pay $625.00 to get down to 10%"))
  }

  @Test
  fun a_card_over_its_alert_amount_is_flagged() {
    val attention = attentionOf(listOf(card("Lucerne Card", 6000, 80000, 22, 17, alert = 5000)))

    assertTrue(attention.any { it.startsWith("Lucerne Card") })
  }

  @Test
  fun cards_show_utilization_across_all_of_them() {
    val report = BudgetReport.build(
      today, emptyList(), emptyList(),
      listOf(card("Contoso Card", 87500, 250000, 9, 3), card("Lucerne Card", 8000, 80000, 22, 17)),
      emptyList(),
    )

    val all = section(report, "CARDS").rows.single { it.label == "All cards" }
    assertEquals("$955.00 of $3,300.00, 29%", all.value)
    assertFalse(all.flagged)
  }

  @Test
  fun a_card_closing_within_three_days_over_30_percent_says_what_to_pay_before_then() {
    val cases = listOf(
      5 to "Contoso Card closes tomorrow. Pay $125.00 before then to get to 30%.",
      7 to "Contoso Card closes Saturday. Pay $125.00 before then to get to 30%.",
      4 to "Contoso Card closes today. Pay $125.00 today to get to 30%.",
    )
    for ((closeDay, expected) in cases) {
      val attention = attentionOf(listOf(card("Contoso Card", 87500, 250000, closeDay, 20)))

      assertTrue(attention.contains(expected), "Close day $closeDay")
      assertEquals(1, attention.count { it.startsWith("Contoso Card") })
    }
  }

  @Test
  fun a_card_at_exactly_30_percent_with_no_alert_set_says_so_without_a_made_up_alert() {
    val line = attentionOf(listOf(card("Contoso Card", 75000, 250000, 20, 25))).single { it.startsWith("Contoso Card") }

    assertEquals("Contoso Card is at 30%.", line)
    assertFalse(line.contains("you set to hear about"))
  }

  @Test
  fun a_card_over_the_alert_it_was_given_says_so() {
    val attention = attentionOf(listOf(card("Contoso Card", 20000, 250000, 20, 25, alert = 10000)))

    assertTrue(attention.contains("Contoso Card is at $200.00, above the $100.00 you set to hear about."))
  }

  @Test
  fun a_card_closing_later_keeps_the_plain_pay_down_note() {
    val attention = attentionOf(listOf(card("Contoso Card", 87500, 250000, 8, 20)))

    assertTrue(attention.contains("Contoso Card is at 35%. Paying $125.00 brings it down to 30%."))
  }

  // Stale balances and attention lines

  @Test
  fun balances_set_more_than_a_week_ago_are_named_in_one_line() {
    val day = LocalDate(2026, 11, 11)
    val accounts = listOf(
      BudgetAccount("Northwind Bank checking", AccountKind.Checking, 50000, day.minusDays(12)),
      card("Contoso Card", 10000, 250000, 9, 3, updatedOn = day.minusDays(9)),
      card("Lucerne Card", 10000, 80000, 22, 17, updatedOn = day.minusDays(7)),
      BudgetAccount("Cushion fund", AccountKind.Cushion, 50000, day.minusDays(40)),
    )

    assertEquals("Checking last set 12 days ago, Contoso Card 9 days ago", BudgetReport.staleLine(accounts, day))
    assertEquals("Contoso Card last set 9 days ago", BudgetReport.staleLine(accounts.drop(1), day))
    assertNull(BudgetReport.staleLine(accounts.drop(2), day))
  }

  @Test
  fun attention_lines_drop_the_as_of_date() {
    assertEquals("Contoso Card: $1,250.00 of $2,500.00, 50%", BudgetReport.shortAttention("Contoso Card (as of Oct 7): $1,250.00 of $2,500.00, 50%"))
    assertEquals("Groceries: over", BudgetReport.shortAttention("Groceries: over"))
  }

  // Category details

  @Test
  fun category_details_cover_the_month_and_this_week() {
    val details = BudgetReport.categories(
      LocalDate(2026, 11, 1), today,
      listOf(BudgetCategory("Groceries", 22500, BudgetPeriod.Week), BudgetCategory("Rides", null)),
      listOf(
        row(LocalDate(2026, 11, 1), "Trader Joe's", 20000, "Groceries"),
        row(today, "Trader Joe's", 8000, "Groceries"),
        row(today, "Gift", 5000, "Groceries", oneOff = true),
        row(today, "Old category", 700, "Pets"),
        row(LocalDate(2026, 10, 30), "Last month", 900, "Rides"),
      ),
    )

    val groceries = details[0]
    assertEquals(28000L, groceries.monthCents)
    assertEquals(8000L, groceries.weekCents)
    assertTrue(groceries.isOver)
    assertEquals(3, groceries.rows.size)
    assertEquals(0L, details[1].monthCents)
    assertEquals("Pets", details[2].name)

    val top = BudgetReport.topMerchants(details).rows
    assertEquals(ReportRow("Trader Joe's (2)", "$280.00"), top[0])
  }

  @Test
  fun a_past_month_has_no_week_figures() {
    val details = BudgetReport.categories(LocalDate(2026, 10, 1), LocalDate(2026, 11, 4), listOf(BudgetCategory("Groceries", 22500)), emptyList())

    assertNull(details.single().weekCents)
  }

  @Test
  fun a_monthly_category_is_judged_only_on_its_month() {
    val details = BudgetReport.categories(LocalDate(2026, 11, 1), today, listOf(BudgetCategory("Wants", 5000)), listOf(row(today, "Megamart", 4000, "Wants")))

    val wants = details.single()
    assertNull(wants.weekCapCents)
    assertFalse(wants.isOver)
    assertEquals(1000L, BudgetReport.leftThisMonth(details))
    assertEquals(0L, BudgetReport.leftThisWeek(details))
  }

  @Test
  fun week_and_month_money_left_never_overlap() {
    val details = BudgetReport.categories(
      LocalDate(2026, 11, 1), today,
      listOf(BudgetCategory("Groceries", 22500, BudgetPeriod.Week), BudgetCategory("Buffer", 12500)),
      listOf(row(today, "Trader Joe's", 2000, "Groceries"), row(today, "Target", 2500, "Buffer")),
    )

    assertEquals(BudgetMath.weeklyCap(22500) - 2000, BudgetReport.leftThisWeek(details))
    assertEquals(10000L, BudgetReport.leftThisMonth(details))
  }

  @Test
  fun a_refund_in_a_category_with_no_weekly_cap_adds_nothing_to_the_week() {
    val categories = listOf(BudgetCategory("Groceries", 28600, BudgetPeriod.Week), BudgetCategory("Wants", 10000))
    // $40.00 back in Wants this week, with nothing else spent: the week is Groceries' $66.00, not $106.00.
    val monthly = BudgetReport.categories(LocalDate(2026, 11, 1), today, categories, listOf(row(today, "Megamart refund", -4000, "Wants")))
    assertEquals(6600L, BudgetReport.leftThisWeek(monthly))
    assertEquals(14000L, BudgetReport.leftThisMonth(monthly))

    // And one in a category with no cap at all adds nothing to the week or the month.
    val loose = BudgetReport.categories(LocalDate(2026, 11, 1), today, categories, listOf(row(today, "Made up shop refund", -2500, "Gifts")))
    assertEquals(6600L, BudgetReport.leftThisWeek(loose))
    assertEquals(10000L, BudgetReport.leftThisMonth(loose))
  }

  // Wait list, coming up and other income

  @Test
  fun wait_list_coming_up_and_other_income_show_in_the_report() {
    val now = LocalDateTime(2026, 11, 4, 12, 0)
    val sections = BudgetReport.extras(
      now,
      listOf(WaitItem("Headphones", 8000, now.minusHours(1)), WaitItem("Keyboard", 6000, now.minusHours(49))),
      listOf(ScheduledItem("Paycheck", 85000, listOf(10, 25), true)),
      listOf(OtherIncome(LocalDate(2026, 11, 1), "Freelance", 40000)),
    )

    val wait = sections[0].rows
    assertEquals("$80.00, ready Nov 6, 11:00 AM", wait[0].value)
    assertTrue(wait[1].flagged)
    assertEquals("Paycheck, expected Nov 10", sections[1].rows.single().label)
    assertEquals("$100.00", sections[2].rows[1].value)
  }

  @Test
  fun a_transfer_coming_up_says_how_the_last_one_went() {
    val now = LocalDateTime(2026, 11, 20, 12, 0)
    val transfer = ScheduledItem("Fabrikam transfer", -10000, listOf(3), id = 1)
    val seen = TransferStatus("Fabrikam transfer", LocalDate(2026, 11, 3), 10000, TransferState.Confirmed, "Seen in the checking export Nov 4", false)

    val sections = BudgetReport.extras(now, emptyList(), listOf(transfer), emptyList(), transfers = listOf(seen))

    assertNotNull(sections.single().rows.firstOrNull { it.label == "Fabrikam transfer, Dec 3 (last one, Nov 3: confirmed)" })
  }
}
