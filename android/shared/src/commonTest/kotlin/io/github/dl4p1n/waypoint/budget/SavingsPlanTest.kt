package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** Ports the pure SavingsPlan cases of the PC's SavingsGoalTests.cs. */
class SavingsPlanTest {
  // A Monday. Paydays on the 10th and 25th land Nov 10, Nov 25, Dec 10, Dec 24, Jan 8, Jan 25, Feb 10, and Feb 25
  // before Mar 1, so a $500 goal is $62.50 a paycheck.
  private val today = LocalDate(2026, 11, 2)
  private val march = LocalDate(2027, 3, 1)
  private val paycheck = ScheduledItem("Paycheck", 85000, listOf(10, 25), true)

  private fun cushion(cents: Long) = BudgetAccount("Fabrikam cushion", AccountKind.Cushion, cents, today)

  private fun checking(cents: Long) = BudgetAccount("Northwind Bank checking", AccountKind.Checking, cents, today)

  private fun goal(by: LocalDate? = march) = SavingsGoal(50000, by, today, 20000)

  @Test
  fun a_dated_goal_is_split_across_the_paychecks_before_it() {
    val status = SavingsPlan.status(goal(), listOf(cushion(20000)), today, listOf(paycheck))

    assertEquals(0L, status.savedCents)
    assertEquals(6250L, status.perPaycheckCents)
    assertEquals(6250L, status.setAsideCents)
    assertEquals(LocalDate(2026, 11, 10), status.nextPayday)
    assertTrue(SavingsPlan.describe(status, today).contains("$62.50 a paycheck"))
  }

  @Test
  fun money_added_to_savings_since_the_goal_was_set_counts_toward_it() {
    val accounts = listOf(cushion(30000), BudgetAccount("Roth IRA", AccountKind.Invested, 5000, today), checking(90000))

    val status = SavingsPlan.status(goal(), accounts, today, listOf(paycheck))

    assertEquals(15000L, status.savedCents)
    assertEquals(35000L, status.leftCents)
    assertEquals(status.fill, 0.001, 0.3)
  }

  @Test
  fun a_savings_transfer_already_scheduled_before_payday_counts_toward_the_share() {
    val transfer = ScheduledItem("Fabrikam transfer", -4000, listOf(4))

    val status = SavingsPlan.status(goal(), listOf(cushion(20000)), today, listOf(paycheck, transfer))

    assertEquals(2250L, status.setAsideCents)
  }

  @Test
  fun without_a_pay_schedule_the_pace_is_by_the_month() {
    val status = SavingsPlan.status(goal(), listOf(cushion(20000)), today, emptyList())

    assertEquals(12500L, status.perMonthCents)
    assertEquals(12500L, status.setAsideCents)
    assertNull(status.nextPayday)
  }

  @Test
  fun a_goal_with_no_date_has_no_pace_and_a_met_goal_needs_nothing() {
    val undated = SavingsPlan.status(SavingsGoal(50000, null, today, 0), listOf(cushion(10000)), today, listOf(paycheck))
    val met = SavingsPlan.status(goal(), listOf(cushion(80000)), today, listOf(paycheck))

    assertEquals(0L, undated.setAsideCents)
    assertEquals(40000L, undated.leftCents)
    assertTrue(SavingsPlan.describe(undated, today).contains("$400.00 to go"))
    assertTrue(met.isMet)
    assertEquals(0L, met.setAsideCents)
    assertTrue(SavingsPlan.describe(met, today).contains("reached it"))
  }

  @Test
  fun without_a_savings_balance_the_goal_says_nothing_measures_it_yet() {
    val status = SavingsPlan.status(goal(), listOf(checking(50000)), today, listOf(paycheck))

    assertFalse(status.hasSavingsAccount)
    assertTrue(SavingsPlan.describe(status, today).contains("don't have a savings or cushion balance"))
    // The phones read no sentences about money, so it points to the + form.
    assertTrue(SavingsPlan.describe(status, today).endsWith("Add one with + on Budget, then Set a balance."))
  }

  @Test
  fun a_date_that_has_come_says_so_kindly() {
    val status = SavingsPlan.status(goal(by = today), listOf(cushion(30000)), today, listOf(paycheck))

    assertTrue(SavingsPlan.pace(status, today).startsWith("The date has come, with $400.00 to go."))
  }

  @Test
  fun transfer_names_are_told_apart_from_bills() {
    assertTrue(SavingsPlan.isTransfer("Fabrikam transfer"))
    assertTrue(SavingsPlan.isTransfer("Savings"))
    assertTrue(SavingsPlan.isTransfer("Invest in index fund"))
    assertFalse(SavingsPlan.isTransfer("Phone bill"))
    assertFalse(SavingsPlan.isTransfer("Streamco"))
    assertTrue(SavingsPlan.isInvesting("Roth IRA buy"))
    assertFalse(SavingsPlan.isInvesting("Cushion transfer"))
  }

  @Test
  fun the_phone_has_no_brokerage_name_so_only_the_plain_words_make_a_transfer() {
    assertTrue(SavingsPlan.isTransfer("Brokerage on the 3rd"))
    assertFalse(SavingsPlan.isTransfer("Adatum on the 3rd"))
  }
}
