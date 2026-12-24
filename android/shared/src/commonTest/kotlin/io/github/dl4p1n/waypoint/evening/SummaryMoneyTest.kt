package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.budget.BudgetData
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.budget.SummaryMoney
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.budget.BudgetAccountEntity
import io.github.dl4p1n.waypoint.data.budget.BudgetCategoryEntity
import io.github.dl4p1n.waypoint.data.budget.ExpenseEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/** The budget's lines in the morning briefing and the Sunday summary. Everything is made up; Dec 7 2026 is a Monday. */
class SummaryMoneyTest {
  private var now = LocalDateTime(2026, 12, 8, 7, 30)

  @Test
  fun the_morning_has_safe_to_spend_the_study_window_and_what_needs_attention_in_the_pcs_order() = withStore { db, store ->
    fill(db, store)
    db.items().insert(ItemEntity(kind = "Exam", title = "Made-up midterm", dueDate = "2026-12-10"))
    db.items().insert(ItemEntity(kind = "Deadline", title = "Essay draft", dueDate = "2026-12-08"))
    // $310 a month, $70 spent, 24 days left with today.
    assertEquals(
      "Due today: Essay draft\n" +
        "Safe to spend today: \$10.00. Contoso Card last set 27 days ago\n" +
        "Study window: 8:00 AM to 8:50 AM for Made-up midterm (Thu)\n" +
        "Food is \$20.00 over this month's \$50.00 budget.",
      summary(store),
    )
  }

  @Test
  fun a_summary_written_ahead_says_the_day_its_figures_are_from() = withStore { db, store ->
    fill(db, store)
    now = LocalDateTime(2026, 12, 7, 14, 30)
    val bodies = store.notifications(nights = 7).associate { it.id to it.body }
    assertEquals(
      "Safe to spend today: \$10.00 (as of Dec 7). Contoso Card last set 27 days ago\nBudget as of Dec 7:\nFood is \$20.00 over this month's \$50.00 budget.",
      bodies["briefing:2026-12-08"],
    )
    assertEquals("Nothing due in the week ahead.\nBudget as of Dec 7:\nFood is \$20.00 over this month's \$50.00 budget.", bodies["week:2026-12-13"]!!.lines().take(3).joinToString("\n"))

    // Set again that morning, before it goes out: today's figures.
    now = LocalDateTime(2026, 12, 8, 0, 5)
    assertEquals("Safe to spend today: \$10.00. Contoso Card last set 27 days ago\nFood is \$20.00 over this month's \$50.00 budget.", store.notifications(nights = 1).single { it.id == "briefing:2026-12-08" }.body)
  }

  @Test
  fun sunday_has_what_needs_attention_and_two_lines_of_the_spending_review() = withStore { db, store ->
    fill(db, store)
    // November: 10 purchases, $100 against the $310.
    for (day in 1..10) db.budget().insertExpense(ExpenseEntity(title = "Made-up lunch", dueDate = LocalDate(2026, 11, day).toString(), amountCents = 1_000, category = "Food", createdAt = "2026-11-10T12:00:00"))
    now = LocalDateTime(2026, 12, 13, 18, 0)
    val lines = summary(store).lines()
    assertEquals(listOf("Nothing due in the week ahead.", "Food is \$20.00 over this month's \$50.00 budget."), lines.take(2))
    assertEquals(review(BudgetStore(db, { now }, TimeZone.UTC).current()), lines.drop(2))
    assertEquals(2, lines.drop(2).size)
  }

  @Test
  fun a_budget_that_is_empty_or_cannot_be_read_leaves_the_rest_of_the_summary() {
    withStore { _, store -> assertEquals(Briefing.NOTHING_TODAY, summary(store)) }
    withStore(budget = { error("made-up trouble") }) { db, store ->
      db.items().insert(ItemEntity(kind = "Deadline", title = "Essay draft", dueDate = "2026-12-08"))
      assertEquals("Due today: Essay draft", summary(store).lines().first())
    }
  }

  @Test
  fun the_budget_is_read_only_for_a_summary() {
    var reads = 0
    withStore(budget = { reads++; BudgetData() }) { _, store ->
      store.checkDue()
      assertEquals(1, reads)
      store.checkDue()
      now = LocalDateTime(2026, 12, 8, 21, 0)
      store.checkDue()
      assertEquals(1, reads)
    }
  }

  private fun review(data: BudgetData) = SummaryMoney.read(data, now, now.date, TimeZone.UTC, week = true).review

  private suspend fun summary(store: EveningStore) = store.checkDue().filterIsInstance<EveningNotice.Summary>().single().text

  private suspend fun fill(db: WaypointDatabase, store: EveningStore) {
    store.setPreference("monthly_budget_cents", "31000")
    db.budget().insertCategory(BudgetCategoryEntity(name = "Food", monthlyCents = 5_000))
    db.budget().insertAccount(BudgetAccountEntity(name = "Contoso Card", kind = "Card", balanceCents = 1_000, updatedOn = "2026-11-11"))
    db.budget().insertExpense(ExpenseEntity(title = "Made-up groceries", dueDate = "2026-12-03", amountCents = 7_000, category = "Food", createdAt = "2026-12-03T12:00:00"))
  }

  private fun withStore(budget: (suspend () -> BudgetData?)? = null, block: suspend (WaypointDatabase, EveningStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    val calendar =
      object : EveningCalendar {
        // A class at 9:00, ten minutes away.
        override suspend fun busyOn(day: LocalDate, zone: TimeZone) = listOf(BusyTime(LocalDateTime(day, LocalTime(8, 50)), LocalDateTime(day, LocalTime(10, 0))))
      }
    try {
      val money = BudgetStore(db, { now }, TimeZone.UTC)
      runBlocking { block(db, EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC }, calendar, budget = budget ?: { money.current() })) }
    } finally {
      db.close()
    }
  }
}
