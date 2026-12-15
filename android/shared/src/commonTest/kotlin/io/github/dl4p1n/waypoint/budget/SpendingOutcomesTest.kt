package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Ports the pure SpendingOutcomes cases of the PC's SpendingOutcomesTests.cs. */
class SpendingOutcomesTest {
  // Mid-November, so October is the latest full month and nothing reads the real clock.
  private val today = LocalDate(2026, 11, 9)
  private val now = LocalDateTime(2026, 11, 9, 12, 0)
  private val longAgo = LocalDate(2025, 1, 1)
  private val caps = listOf(BudgetCategory("Food", 20000), BudgetCategory("Fun", 5000))

  private fun wait(decision: String, cents: Long = 5000) = SettledWait("headphones", cents, now.minusDays(10), decision)

  /** Ten purchases in a month, split so the category's total is what's asked for, plus filler in Buffer. */
  private fun month(year: Int, month: Int, category: String, totalCents: Long): List<SpendingRow> {
    val first = LocalDate(year, month, 1)
    val rows = mutableListOf(SpendingRow(first, "Store", totalCents, category, false, 0))
    for (day in 1 until SpendingOutcomes.MIN_PURCHASES_FOR_MONTH) rows += SpendingRow(first.plusDays(day.toLong()), "Filler", 100, "Buffer", false, 0)
    return rows
  }

  private fun lines(waits: List<SettledWait> = emptyList(), spending: List<SpendingRow> = emptyList(), startedOn: LocalDate? = longAgo): List<String> =
    SpendingOutcomes.build(today, waits, caps, spending, startedOn).rows.map { it.label }

  // The wait list

  @Test
  fun with_nothing_decided_it_says_there_is_no_way_to_tell() {
    val lines = lines()

    assertEquals("Wait list: nothing decided yet, so there's no way to tell if waiting helps.", lines[0])
    assertTrue(lines[1].startsWith("Spending review: not enough yet."))
    assertTrue(lines.last().contains("aren't kept"))
  }

  @Test
  fun two_decisions_are_not_enough() {
    assertEquals("Wait list: not enough yet. 2 decisions so far, and it takes 3 to say anything.", lines(listOf(wait("skipped"), wait("bought")))[0])
  }

  @Test
  fun skipped_purchases_count_as_money_not_spent() {
    val waits = listOf(wait("skipped", 8000), wait("Skipped", 2000), wait("bought"), wait("decided"))

    assertEquals("Wait list: you let go of 2 of the 3 things you parked, about $100.00 not spent. 1 more came off without saying which.", lines(waits)[0])
  }

  @Test
  fun buying_everything_says_waiting_has_not_changed_much() {
    assertEquals("Wait list: you bought all 3 things you parked, so waiting hasn't changed what you buy yet.", lines(listOf(wait("bought"), wait("bought"), wait("bought")))[0])
  }

  // The months after going over a cap

  @Test
  fun counts_how_often_the_month_after_going_over_came_down() {
    // Over in June, July, and August; lower in July, August, and September, then flat in October.
    val spending = month(2026, 6, "Food", 30000) + month(2026, 7, "Food", 25000) + month(2026, 8, "Food", 22000) +
      month(2026, 9, "Food", 18000) + month(2026, 10, "Food", 18000)

    val lines = lines(spending = spending)

    assertEquals("Spending review: after a month over budget, the next month was lower 3 of 3 times, about $120.00 less in all (Food).", lines[1])
    assertTrue(lines[2].contains("today's budgets"))
  }

  @Test
  fun says_so_when_spending_went_up_after() {
    val spending = month(2026, 7, "Fun", 6000) + month(2026, 8, "Fun", 7000) + month(2026, 9, "Fun", 9000) + month(2026, 10, "Fun", 9500)

    assertEquals("Spending review: after a month over budget, the next month was lower 0 of 3 times, though about $35.00 more in all (Fun).", lines(spending = spending)[1])
  }

  @Test
  fun months_before_waypoint_was_used_and_the_current_month_do_not_count() {
    // Every month is over, but use started in October, so only September into October could count, and that's one.
    val spending = month(2026, 6, "Food", 30000) + month(2026, 7, "Food", 30000) + month(2026, 8, "Food", 30000) +
      month(2026, 9, "Food", 30000) + month(2026, 10, "Food", 30000) + month(2026, 11, "Food", 1000)

    assertEquals(
      "Spending review: not enough yet. It takes 3 months over budget, each followed by a full month, and there is 1 so far.",
      lines(spending = spending, startedOn = LocalDate(2026, 10, 3))[1],
    )
  }

  @Test
  fun a_thin_month_and_one_off_charges_are_left_out() {
    val thin = listOf(SpendingRow(LocalDate(2026, 8, 3), "Store", 30000, "Food", false, 0))
    val oneOff = month(2026, 9, "Buffer", 100) + SpendingRow(LocalDate(2026, 9, 3), "Concert", 90000, "Fun", true, 0)

    assertTrue(lines(spending = thin + month(2026, 9, "Food", 100) + oneOff + month(2026, 10, "Fun", 100))[1].contains("there are 0 so far"))
  }

  // The page

  @Test
  fun the_page_shows_one_short_line_until_there_is_something_to_report() {
    val empty = SpendingOutcomes.build(today, emptyList(), caps, emptyList(), longAgo)
    assertEquals(listOf(SpendingOutcomes.NOT_YET), SpendingOutcomes.forPage(empty).rows.map { it.label })

    val decided = (1..3).map { SettledWait("Thing $it", 2000, now.minusDays(it.toLong()), "skipped") }
    val page = SpendingOutcomes.forPage(SpendingOutcomes.build(today, decided, caps, emptyList(), longAgo)).rows.map { it.label }
    assertEquals(1, page.size)
    assertTrue(page.single().startsWith("Wait list: you let go of 3"))
  }
}
