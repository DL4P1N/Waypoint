package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Finding purchases, ported from the PC's FindAnywhereTests.cs (SearchPurchases) and BudgetView.Matches. */
class PurchaseSearchTest {
  private val zone = TimeZone.of("America/Denver")
  private val today = LocalDate(2026, 11, 9)

  private fun typed(id: Long, title: String, cents: Long, day: LocalDate, category: String) =
    ExpenseRow(id, title, day.toString(), cents, category, createdAt = "${day}T12:00:00", uid = "u$id")

  private val data = BudgetData(
    expenses = listOf(
      typed(1, "Corner Taqueria", 1200, today.minusMonths(3), "Food"),
      typed(2, "Corner Taqueria", 1400, today, "Food"),
      typed(3, "Fuel Stop", 4000, today, "Gas"),
      typed(4, "Corner Taqueria", 900, today, "Food").copy(canceled = true),
      ExpenseRow(5, "TST* CORNER TAQUERIA 0042", today.minusDays(1).toString(), 800, "Food", importKey = "msg-1", account = "Maple Card", createdAt = "${today}T08:00:00", uid = "u5"),
    ),
  )

  private fun search(query: String, limit: Int = 10) = PurchaseSearch.search(data, query, today, limit, zone)

  @Test
  fun purchases_are_found_in_any_month_by_merchant_or_category_newest_first() {
    assertEquals(listOf(1400L, 800L, 1200L), search("taqueria").map { it.amountCents })
    assertEquals(listOf("Fuel Stop"), search("fuel").map { it.title })
    assertEquals(3, search("food").size)
    assertEquals(1, search("taqueria", limit = 1).size)
    assertTrue(search("").isEmpty())
    assertTrue(search("   ").isEmpty())
  }

  @Test
  fun every_word_typed_has_to_match() {
    assertEquals(listOf(1400L, 800L, 1200L), search("corner food").map { it.amountCents })
    assertTrue(search("corner gas").isEmpty())
  }

  @Test
  fun the_budget_page_search_takes_the_text_whole_and_checks_the_clean_name_too() {
    val row = SpendingRow(today, "TST* CORNER TAQUERIA 0042", 800, "Food", false, 0)

    assertTrue(PurchaseSearch.matches(row, ""))
    assertTrue(PurchaseSearch.matches(row, "food"))
    assertTrue(PurchaseSearch.matches(row, "Corner Taqueria"))
    assertFalse(PurchaseSearch.matches(row, "taqueria food"))
  }
}
