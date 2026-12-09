package io.github.dl4p1n.waypoint.core.budget

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ports the pure NetWorthTrend and MonthlySummary cases of the PC's NetWorthTests.cs. */
class NetWorthTest {
  private val today = LocalDate.of(2026, 11, 9)
  private val october = LocalDate.of(2026, 10, 1)

  private fun snapshot(day: LocalDate, net: Long) = NetWorthSnapshot(day, net, 0, emptyMap())

  private fun pairs(rows: List<ReportRow>) = rows.map { it.label to it.value }

  @Test
  fun a_snapshot_keeps_net_worth_and_each_part() {
    val snapshot = NetWorthSnapshot.from(
      today,
      listOf(
        BudgetAccount("Northwind Bank checking", AccountKind.Checking, 60000, today),
        BudgetAccount("Contoso Card", AccountKind.Card, 12000, today, 250000),
      ),
    )

    assertEquals(60000L, snapshot.assetsCents)
    assertEquals(12000L, snapshot.owedCents)
    assertEquals(48000L, snapshot.netCents)
    assertEquals(60000L, snapshot.parts["Northwind Bank checking"])
    assertEquals(12000L, snapshot.parts["Contoso Card"])
  }

  @Test
  fun by_month_shows_each_months_last_figure_newest_first_with_the_change() {
    val section = NetWorthTrend.byMonth(listOf(
      snapshot(LocalDate.of(2026, 9, 12), 90000),
      snapshot(LocalDate.of(2026, 9, 30), 100000),
      snapshot(LocalDate.of(2026, 10, 15), 110000),
      snapshot(LocalDate.of(2026, 10, 31), 125000),
      snapshot(LocalDate.of(2026, 11, 9), 120000),
    ))

    assertEquals("NET WORTH BY MONTH", section.title)
    assertEquals(
      listOf(
        "November 2026, as of Nov 9" to "$1,200.00  (-$50.00)",
        "October 2026, as of Oct 31" to "$1,250.00  (+$250.00)",
        "September 2026, as of Sep 30" to "$1,000.00",
      ),
      pairs(section.rows),
    )
  }

  @Test
  fun by_month_shows_only_the_months_asked_for() {
    val snapshots = (1..8).map { snapshot(LocalDate.of(2026, it, 15), it * 1000L) }

    assertEquals(NetWorthTrend.MONTHS_SHOWN, NetWorthTrend.byMonth(snapshots).rows.size)
    assertEquals(2, NetWorthTrend.byMonth(snapshots, 2).rows.size)
  }

  @Test
  fun the_line_needs_two_snapshots() {
    assertEquals(emptyList<Long>(), NetWorthTrend.line(listOf(snapshot(today, 100))))
    assertEquals(listOf(100L, 300L), NetWorthTrend.line(listOf(snapshot(today, 300), snapshot(today.minusDays(1), 100))))
  }

  @Test
  fun a_change_shows_its_sign() {
    assertEquals("+$40.00", NetWorthTrend.signed(4000))
    assertEquals("-$12.50", NetWorthTrend.signed(-1250))
    assertEquals("+$0.00", NetWorthTrend.signed(0))
  }

  @Test
  fun the_monthly_summary_compares_spending_and_counts_income_and_net_worth() {
    val spending = listOf(
      SpendingRow(LocalDate.of(2026, 9, 8), "Kroger", 10000, "Groceries", false, 0),
      SpendingRow(LocalDate.of(2026, 10, 5), "Kroger", 8000, "Groceries", false, 0),
      SpendingRow(LocalDate.of(2026, 10, 20), "Aldi", 4000, "Groceries", false, 0),
      SpendingRow(LocalDate.of(2026, 10, 10), "Movies", 3000, "Fun", false, 1000),
      SpendingRow(LocalDate.of(2026, 10, 12), "Gift", 50000, "Fun", true, 0),
    )
    val deposits = listOf(
      PayDeposit("Paycheck", LocalDate.of(2026, 10, 13), LocalDate.of(2026, 10, 13), 85000, false),
      PayDeposit("Paycheck", LocalDate.of(2026, 10, 27), LocalDate.of(2026, 10, 27), 61000, true),
      PayDeposit("Paycheck", LocalDate.of(2026, 11, 4), LocalDate.of(2026, 11, 4), 85000, false),
    )

    val sections = MonthlySummary.build(
      october,
      today,
      listOf(BudgetCategory("Groceries", 22500), BudgetCategory("Fun", 5000), BudgetCategory("Gas", 4000)),
      spending,
      deposits,
      listOf(OtherIncome(LocalDate.of(2026, 10, 3), "Tutoring", 12000)),
      listOf(snapshot(LocalDate.of(2026, 9, 30), 100000), snapshot(LocalDate.of(2026, 10, 15), 110000), snapshot(LocalDate.of(2026, 10, 31), 125000), snapshot(today, 1)),
    )

    assertEquals(listOf("SPENT IN OCTOBER", "INCOME", "NET WORTH"), sections.map { it.title })
    assertEquals(
      listOf(
        "Groceries" to "$120.00  (September $100.00)",
        "Fun" to "$20.00  (September $0.00)",
        "Total" to "$140.00  (September $100.00)",
      ),
      pairs(sections[0].rows),
    )
    assertEquals(listOf("2 paychecks" to "$1,460.00", "Other income" to "$120.00", "Total" to "$1,580.00"), pairs(sections[1].rows))
    assertEquals(listOf("Sep 30" to "$1,000.00", "Oct 31" to "$1,250.00", "Change" to "+$250.00"), pairs(sections[2].rows))
  }

  @Test
  fun the_current_month_is_so_far_and_tracking_that_started_partway_counts_from_its_first_day() {
    val sections = MonthlySummary.build(
      LocalDate.of(2026, 11, 1),
      today,
      emptyList(),
      emptyList(),
      emptyList(),
      emptyList(),
      listOf(snapshot(LocalDate.of(2026, 11, 3), 50000), snapshot(today, 52500)),
    )

    assertEquals("SPENT IN NOVEMBER SO FAR", sections[0].title)
    assertEquals("No paychecks or other income recorded" to "", sections[1].rows.single().let { it.label to it.value })
    assertEquals("Change" to "+$25.00", sections[2].rows.last().let { it.label to it.value })
  }

  @Test
  fun a_month_without_snapshots_says_it_was_not_tracked() {
    val sections = MonthlySummary.build(october, today, emptyList(), emptyList(), emptyList(), emptyList(), listOf(snapshot(today, 1)))

    assertEquals("Not tracked for this month", sections[2].rows.single().label)
  }

  @Test
  fun a_single_paycheck_reads_as_one_paycheck() {
    val deposits = listOf(PayDeposit("Paycheck", LocalDate.of(2026, 10, 13), LocalDate.of(2026, 10, 13), 85000, false))

    val sections = MonthlySummary.build(october, today, emptyList(), emptyList(), deposits, emptyList(), emptyList())

    assertEquals(listOf("1 paycheck" to "$850.00", "Total" to "$850.00"), pairs(sections[1].rows))
  }
}
