package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** Ports the pure BudgetCoach cases of the PC's BudgetTests.cs and GroceryPurchasesTests.cs. */
class BudgetCoachTest {
  private fun spend(month: Int, day: Int, title: String, cents: Long, category: String, oneOff: Boolean = false) =
    SpendingRow(LocalDate(2026, month, day), title, cents, category, oneOff, 0)

  private fun fill(month: Int, category: String, count: Int, each: Long, title: String = "Cafe"): List<SpendingRow> =
    (1..count).map { spend(month, it, title, each, category) }

  private fun labels(section: ReportSection) = section.rows.map { it.label }

  @Test
  fun review_sizes_the_gap_and_names_the_biggest_merchant() {
    val spending = fill(9, "Food", 12, 2000, "FOOD DELIVERY") + fill(9, "Groceries", 3, 1000)

    val lines = labels(BudgetCoach.review(LocalDate(2026, 10, 2), listOf(BudgetCategory("Food", 8000), BudgetCategory("Groceries", 22500)), spending))

    assertTrue(lines.contains("September total: $270.00 against your $305.00 budget."))
    val food = lines.single { it.startsWith("Food:") }
    assertTrue(food.contains("$240.00 against $80.00 in September"))
    assertTrue(food.contains("8 fewer of your 12 purchases, at about $20.00 each"))
    assertTrue(food.contains("Food Delivery, $240.00 across 12"))
    assertTrue(lines.any { it.startsWith("Groceries averaged $30.00") })
  }

  @Test
  fun review_notices_a_cap_missed_every_month() {
    val spending = listOf(7, 8, 9).flatMap { fill(it, "Shopping", 10, 1000) }

    val line = BudgetCoach.review(LocalDate(2026, 10, 2), listOf(BudgetCategory("Shopping", 5000)), spending).rows.single { it.label.startsWith("Shopping:") }.label

    assertTrue(line.contains("over all 3 months, averaging $100.00"))
    assertTrue(line.endsWith("Want to set a budget for this?"))
  }

  @Test
  fun review_skips_thin_months_and_one_offs() {
    val spending = fill(9, "Food", 12, 500) + spend(10, 2, "Refund", -1000, "Food") + spend(9, 2, "Gift", 90000, "Food", oneOff = true)

    val lines = labels(BudgetCoach.review(LocalDate(2026, 11, 2), listOf(BudgetCategory("Food", 8000)), spending))

    assertTrue(lines.any { it.startsWith("September total: $60.00") })
    assertTrue(lines.none { it.startsWith("Food:") })
  }

  @Test
  fun review_warns_about_pace_mid_month() {
    val spending = fill(9, "Food", 10, 2000)

    val section = BudgetCoach.review(LocalDate(2026, 9, 10), listOf(BudgetCategory("Food", 8000)), spending)

    assertTrue(labels(section).contains("Food is on pace for about $600.00 this month, against $80.00."))
  }

  @Test
  fun review_is_empty_without_spending() {
    assertTrue(BudgetCoach.review(LocalDate(2026, 11, 2), listOf(BudgetCategory("Food", 8000)), emptyList()).rows.isEmpty())
  }

  @Test
  fun the_review_says_nothing_about_categories_with_no_spending_and_folds_the_rest_into_one_line() {
    val today = LocalDate(2026, 11, 9)
    val month = LocalDate(2026, 10, 1)
    val categories = listOf(
      BudgetCategory("Groceries", 32000),
      BudgetCategory("Fun", 10000),
      BudgetCategory("Gas", 10000),
      BudgetCategory("Gifts", 10000),
    )
    val spending = (1..10).map { SpendingRow(month.plusDays(it.toLong()), "Store", 100, if (it % 2 == 0) "Fun" else "Gas", false, 0) }

    val lines = labels(BudgetCoach.review(today, categories, spending))

    assertTrue(lines.none { it.contains("$0.00") })
    val folded = lines.single { it.contains("less than half") }
    assertTrue(folded.startsWith("Fun and Gas each used less than half"))
    assertTrue(!folded.contains("room to move"))
  }

  @Test
  fun tip_picks_the_biggest_miss_in_one_line() {
    val spending = fill(9, "Food", 12, 2000) + fill(9, "Shopping", 3, 2000)

    val tip = BudgetCoach.tip(LocalDate(2026, 10, 2), listOf(BudgetCategory("Shopping", 5000), BudgetCategory("Food", 8000)), spending)

    assertEquals("Food was $160.00 over in September. 8 fewer purchases would have kept it within budget.", tip)
    assertNull(BudgetCoach.tip(LocalDate(2026, 10, 2), listOf(BudgetCategory("Food", 90000)), fill(9, "Food", 12, 2000)))
  }
}
