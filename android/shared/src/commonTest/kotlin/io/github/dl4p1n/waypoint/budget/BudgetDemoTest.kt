package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** The iPhone's made-up budget for its screenshots shows what the screenshot is for, early in a month and late in one. */
class BudgetDemoTest {
  @Test
  fun the_demo_has_safe_to_spend_and_a_payment_to_sort_out() {
    for (now in listOf(LocalDateTime(2026, 12, 15, 9, 30), LocalDateTime(2027, 1, 1, 8, 0))) {
      val place = databaseTestPlace() ?: return
      val db = inMemoryWaypointDatabaseBuilder(place).build()
      try {
        runBlocking {
          val store = BudgetStore(db, { now }, TimeZone.of("America/Chicago"))
          BudgetDemo.putIn(store)
          val page = BudgetPage.read(store.snapshot(), LocalDate(now.year, now.month, 1), now.date, store.zone, now)
          val safe = assertNotNull(page.safeToSpend, "safe to spend on ${now.date}")
          assertTrue(safe > 0, "some left to spend on ${now.date}")
          val question = page.repayments.single()
          assertEquals(BudgetDemo.PAYER, question.repayment.payer)
          assertTrue(question.candidates.isNotEmpty(), "the café is one it could be for")
          assertEquals(3, page.categories.size)
          assertTrue(page.accounts.any { it.name == BudgetDemo.CUSHION && it.kind == AccountKind.Cushion })
          assertEquals(1, page.waitList.size)
          assertNotNull(page.payForm)
          assertNotNull(page.savingsGoal)
          assertEquals(if (now.day == 1) 1 else 4, page.month.sumOf { it.rows.size })
        }
      } finally {
        db.close()
      }
    }
  }
}
