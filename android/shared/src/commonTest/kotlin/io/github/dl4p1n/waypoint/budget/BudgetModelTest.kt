package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.data.budget.BudgetCategoryEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** The Budget page's screen logic, as the Android app's BudgetViewModel has it, on the shared database. All made up. */
class BudgetModelTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)

  @Test
  fun the_page_reads_moves_by_month_and_undoes_a_delete() = withModel { store, scope ->
    store.change { addCategory("Fun", 5000, BudgetPeriod.Month) }
    val id = store.change { addExpense("Made up cinema", 1200, "Fun", LocalDate(2026, 11, 20)) }!!.itemId!!

    val model = BudgetModel(store, scope)
    val first = model.state.first { it.loaded }
    assertEquals(LocalDate(2026, 12, 1), first.month)
    assertEquals(BudgetSection.Overview, first.section)
    assertFalse(first.canGoForward)

    model.nextMonth()
    assertEquals(LocalDate(2026, 12, 1), model.state.value.month)
    model.previousMonth()
    // The month changes at once; its page follows once it has been read.
    val november = model.state.first { it.month == LocalDate(2026, 11, 1) && it.page.month.any { detail -> detail.rows.isNotEmpty() } }
    assertEquals(listOf("Made up cinema"), november.shownPurchases.flatMap { (_, rows) -> rows.map { it.title } })

    model.search("cinema")
    assertEquals(BudgetSection.Purchases, model.state.value.section)
    assertTrue(model.state.value.isOpen("Fun"))
    model.search("bowling")
    assertTrue(model.state.value.shownPurchases.isEmpty())
    model.search("")

    val row = november.page.month.single { it.name == "Fun" }.rows.single()
    model.delete(row).join()
    val bar = assertNotNull(model.state.value.bar)
    assertTrue(store.snapshot().expenses.single { it.id == id }.canceled)
    model.undo(bar)!!.join()
    assertNull(model.state.value.bar)
    assertFalse(store.snapshot().expenses.single { it.id == id }.canceled)
  }

  @Test
  fun a_repayment_recorded_or_taken_back_can_be_undone_from_the_bar() = withModel { store, scope ->
    store.change { addCategory("Fun", 5000, BudgetPeriod.Month) }
    val id = store.change { addExpense("Made up cinema", 2400, "Fun", LocalDate(2026, 12, 3)) }!!.itemId!!
    val model = BudgetModel(store, scope)
    model.state.first { it.loaded }
    suspend fun recorded() = store.snapshot().expenses.single { it.id == id }.reimbursedCents

    // The form's save: the wrong amount is one tap from being taken back.
    model.formDone(model.submit { recordRepayment(id, 2400) })
    assertEquals(2400L, recorded())
    val saved = assertNotNull(model.state.value.bar)
    assertEquals("Marked \$24.00 repaid on Made up cinema", saved.text)
    model.undo(saved)!!.join()
    assertEquals(0L, recorded())
    assertEquals("Nothing is marked repaid on Made up cinema now", model.state.value.bar?.text)

    // The menu's Take back repayment, and its Undo.
    model.submit { recordRepayment(id, 1000) }
    model.run { takeBackRepayment(id) }.join()
    assertEquals(0L, recorded())
    val taken = assertNotNull(model.state.value.bar)
    assertEquals("Took back \$10.00 repaid on Made up cinema", taken.text)
    model.undo(taken)!!.join()
    assertEquals(1000L, recorded())
  }

  @Test
  fun a_purchase_find_opened_shows_in_its_month_with_its_category_open() = withModel { store, scope ->
    store.change { addCategory("Fun", 5000, BudgetPeriod.Month) }
    val id = store.change { addExpense("Made up arcade", 900, "Fun", LocalDate(2026, 10, 3)) }!!.itemId!!
    val model = BudgetModel(store, scope, found = id)
    val state = model.state.first { it.month == LocalDate(2026, 10, 1) }
    assertEquals(BudgetSection.Purchases, state.section)
    assertEquals(setOf("Fun"), state.expanded)
  }

  @Test
  fun past_midnight_the_page_reads_the_new_day_and_a_page_on_the_old_month_moves_on() {
    var clock = LocalDateTime(2026, 12, 31, 23, 59, 0)
    withModel({ clock }) { store, scope ->
      store.change { addCategory("Fun", 5000, BudgetPeriod.Month) }
      val model = BudgetModel(store, scope)
      assertEquals(LocalDate(2026, 12, 31), model.state.first { it.loaded }.today)
      clock = LocalDateTime(2027, 1, 1, 0, 1, 0)
      model.checkDay()
      val after = model.state.first { it.today == LocalDate(2027, 1, 1) }
      assertEquals(LocalDate(2027, 1, 1), after.month)
      assertTrue(after.loaded)
      assertFalse(after.canGoForward)
    }
  }

  @Test
  fun the_day_ticks_over_without_being_asked_and_an_older_month_stays_put() {
    var clock = LocalDateTime(2026, 12, 31, 23, 59, 0)
    withModel({ clock }) { store, scope ->
      val model = BudgetModel(store, scope, dayCheckMs = 20)
      model.state.first { it.loaded }
      model.previousMonth()
      model.state.first { it.loaded && it.month == LocalDate(2026, 11, 1) }
      clock = LocalDateTime(2027, 1, 1, 0, 1, 0)
      val after = model.state.first { it.today == LocalDate(2027, 1, 1) }
      assertEquals(LocalDate(2026, 11, 1), after.month)
      assertTrue(after.canGoForward)
    }
  }

  @Test
  fun a_row_the_page_cannot_read_leaves_the_page_up_instead_of_failing() =
    // As if synced in from a newer PC: a period this phone doesn't know.
    withModel(seed = { it.budget().insertCategory(BudgetCategoryEntity(name = "Made up", monthlyCents = 1000, period = "Fortnight")) }) { store, scope ->
    val model = BudgetModel(store, scope)
    val state = model.state.first { it.loaded }
    assertEquals(BudgetPage.EMPTY, state.page)
    assertEquals(LocalDate(2026, 12, 1), state.month)
  }

  @Test
  fun a_bank_file_whose_dates_read_both_ways_is_asked_about_before_anything_goes_in() = withModel(monthFirst = false) { store, scope ->
    fun file(vararg rows: String) = StatementFile("Transaction Date,Description,Amount\n" + rows.joinToString("") { "$it\n" })
    val march = file("01/03/2026,CORNER SHOP,4.00", "05/03/2026,PINECREST GROCER,12.50")
    val clear = file("2026-03-07,KIOSK,3.00")
    val checking = StatementFile("Date,Details,Amount,Balance\n02/03/2026,FEE,-4.00,96.00\n")
    suspend fun days() = store.snapshot().expenses.map { it.dueDate }
    val model = BudgetModel(store, scope)

    // The clear file waits too, so what's said at the end is about all of them.
    model.importFiles(listOf(clear, march))!!.join()
    val asked = assertNotNull(model.state.value.unclearDates)
    assertEquals("01/03/2026 could be Mar 1 or Jan 3. The answer is remembered for Contoso Card files.", asked.describe())
    assertEquals(listOf("The day (Mar 1)", "The month (Jan 3)"), listOf(DateOrder.DayFirst, DateOrder.MonthFirst).map(asked::label))
    assertEquals(emptyList(), days())

    // Closed: that file is left out, and the other goes in.
    model.answerDates(null)!!.join()
    assertNull(model.state.value.unclearDates)
    assertEquals("Added 1 purchase to Budget. 1 file couldn't be imported. No order was picked for its dates.", model.state.value.bar?.text)
    assertEquals(listOf<String?>("2026-03-07"), days())
    assertNull(model.answerDates(DateOrder.DayFirst))

    // Each account is asked about once, in one go.
    model.importFiles(listOf(march, checking, march))!!.join()
    model.answerDates(DateOrder.DayFirst)!!.join()
    assertEquals(BankProfiles.CHECKING, model.state.value.unclearDates?.account)
    model.answerDates(DateOrder.MonthFirst)!!.join()
    assertNull(model.state.value.unclearDates)
    assertEquals("Added 2 purchases to Budget. 2 were already counted.", model.state.value.bar?.text)
    assertEquals(listOf<String?>("2026-03-07", "2026-03-01", "2026-03-05"), days())
    assertEquals(listOf("2026-02-03"), store.snapshot().checkingActivity.map { it.postedOn })

    model.importFiles(listOf(march, checking))!!.join()
    assertNull(model.state.value.unclearDates)
  }

  @Test
  fun a_card_file_that_doesnt_show_which_amounts_are_purchases_is_asked_about_one_row() = withModel { store, scope ->
    val minus = StatementFile("Transaction Date,Description,Amount\n2026-03-02,CORNER MARKET,-12.50\n2026-03-03,PIE SHOP,-3.50\n")
    val refund = StatementFile("Transaction Date,Description,Amount\n2026-03-05,SOFA HOUSE,-90.00\n")
    suspend fun amounts() = store.snapshot().expenses.map { it.amountCents }
    val model = BudgetModel(store, scope)

    model.importFiles(listOf(minus))!!.join()
    val asked = assertNotNull(model.state.value.unclearMinus)
    assertEquals("CORNER MARKET, -12.50 on Mar 2. The rest of the file is read the same way.", asked.describe())
    assertEquals(emptyList(), amounts())

    // Closed: the file is left out, and nothing of it is kept as refunds.
    model.answerMinus(null)!!.join()
    assertNull(model.state.value.unclearMinus)
    assertEquals("Couldn't import that file. Purchase or refund wasn't picked for it.", model.state.value.bar?.text)
    assertEquals(emptyList(), amounts())
    assertNull(model.answerMinus(true))

    // Each file that doesn't show it is asked about, and a file holding just one refund can say so.
    model.importFiles(listOf(minus, refund))!!.join()
    model.answerMinus(true)!!.join()
    assertEquals("SOFA HOUSE", model.state.value.unclearMinus?.title)
    model.answerMinus(false)!!.join()
    assertNull(model.state.value.unclearMinus)
    assertEquals("Added 3 purchases to Budget.", model.state.value.bar?.text)
    assertEquals(listOf(1250L, 350L, -9000L), amounts())

    // Picked again, what's kept for the card shows which way the file goes.
    model.importFiles(listOf(minus))!!.join()
    assertNull(model.state.value.unclearMinus)
    assertEquals("Nothing new. All 2 were already counted.", model.state.value.bar?.text)
  }

  @Test
  fun where_the_month_is_written_first_nothing_is_asked() = withModel { store, scope ->
    val model = BudgetModel(store, scope)
    model.importFiles(listOf(StatementFile("Transaction Date,Description,Amount\n01/03/2026,CORNER SHOP,4.00\n")))!!.join()
    assertNull(model.state.value.unclearDates)
    assertEquals(listOf<String?>("2026-01-03"), store.snapshot().expenses.map { it.dueDate })
    assertFalse(store.snapshot().preferences.keys.any { it.startsWith(DateOrders.PREFIX) })
  }

  private fun withModel(clock: () -> LocalDateTime = { now }, monthFirst: Boolean = true, seed: suspend (WaypointDatabase) -> Unit = {}, block: suspend (BudgetStore, CoroutineScope) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        seed(db)
        val job = Job()
        try {
          block(BudgetStore(db, clock, TimeZone.of("America/Denver"), monthFirstRegion = { monthFirst }), CoroutineScope(coroutineContext + job))
        } finally {
          // The model reads the page on Dispatchers.Default. Wait for a read under way to stop before the database
          // closes: one that meets a closed database fails, and on the iPhone that uncaught failure ends the test run.
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
