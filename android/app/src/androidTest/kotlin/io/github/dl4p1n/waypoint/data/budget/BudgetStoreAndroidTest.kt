package io.github.dl4p1n.waypoint.data.budget

import io.github.dl4p1n.waypoint.budget.BudgetStore
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.budget.AccountKind
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Budget page's changes as Room writes: one row each, uids kept, and the PC's renames and merges. */
@RunWith(AndroidJUnit4::class)
class BudgetStoreAndroidTest {
  private val today = LocalDate(2026, 11, 2)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: BudgetStore

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = BudgetStore(db, { today.atTime(10, 0) }, TimeZone.UTC)
  }

  @Test
  fun a_purchase_is_added_with_a_uid_deleted_by_canceling_and_brought_back() = runBlocking {
    repo.change { addCategory("Groceries", 32000, BudgetPeriod.Week) }
    val reply = repo.change { addExpense("Made up market", 1250, null, today) }!!
    val id = reply.itemId!!
    val row = db.budget().allExpenses().single()
    assertEquals(id, row.id)
    assertTrue(row.uid.isNotEmpty())
    assertEquals("", row.category)
    assertEquals("2026-11-02T10:00:00", row.createdAt)

    assertEquals("Deleted \$12.50 for Made up market", repo.change { deletePurchase(id) }!!.text)
    assertTrue(db.budget().allExpenses().single().canceled)
    repo.change { undoDeletePurchase(id) }
    val back = db.budget().allExpenses().single()
    assertFalse(back.canceled)
    assertEquals(row.uid, back.uid)
  }

  @Test
  fun changing_a_category_teaches_the_merchant_and_moves_its_other_purchases() = runBlocking {
    repo.change { addCategory("Groceries", 32000, BudgetPeriod.Month) }
    val first = repo.change { addExpense("MADE UP MARKET 0004412 ZZ", 1250, null, today) }!!.itemId!!
    repo.change { addExpense("Made up market", 900, null, today) }

    assertEquals("Made Up Market now counts as Groceries (2 moved)", repo.change { categorizeMerchant(first, "Groceries") }!!.text)
    assertEquals(listOf("Groceries", "Groceries"), db.budget().allExpenses().map { it.category })
    assertEquals("made up market", db.budget().allMerchantRules().single().match)

    // The rule places the next one typed.
    repo.change { addExpense("Made up market #2", 500, null, today) }
    assertEquals("Groceries", db.budget().allExpenses().last().category)
  }

  @Test
  fun renaming_a_category_moves_its_purchases_and_rules_and_merges_into_one_already_there() = runBlocking {
    repo.change { addCategory("Food", 40000, BudgetPeriod.Month) }
    repo.change { addCategory("Treats", null, BudgetPeriod.Month) }
    val id = repo.change { addExpense("Made up market", 1250, "Food", today) }!!.itemId!!
    repo.change { categorizeMerchant(id, "Food") }

    assertEquals("Food is now Groceries", repo.change { renameCategory("Food", "Groceries") }!!.text)
    assertEquals(listOf("Groceries", "Treats"), db.budget().allCategorys().map { it.name })
    assertEquals("Groceries", db.budget().allExpenses().single().category)
    assertEquals("Groceries", db.budget().allMerchantRules().single().category)

    repo.change { renameCategory("Groceries", "treats") }
    val left = db.budget().allCategorys().single()
    assertEquals("Treats", left.name)
    assertEquals(40000L, left.monthlyCents)
    assertEquals("Treats", db.budget().allExpenses().single().category)
  }

  @Test
  fun a_setting_is_one_row_by_its_uid_changed_in_place() = runBlocking {
    repo.change { setDefaultWaitHours("24") }
    repo.change { setDefaultWaitHours("72") }
    val rows = db.budget().preferences()
    assertEquals(1, rows.size)
    assertEquals("pref:wait_hours", rows.single().uid)
    assertEquals("72", rows.single().value)
    assertEquals("72", repo.snapshot().preferences["wait_hours"])
  }

  @Test
  fun accounts_pay_bills_and_i_got_paid_land_in_their_tables() = runBlocking {
    repo.change { setBalanceForm(null, true, "Made-up Checking", AccountKind.Checking, 40000) }
    repo.change { setBalance("checking", 45000) }
    val account = db.budget().allAccounts().single()
    assertEquals(45000L, account.balanceCents)
    assertNotNull(account.setAt)

    repo.change { setPaySchedule("biweekly", emptyList(), 85000, LocalDate(2026, 11, 3)) }
    repo.change { setPaySchedule("weekly", emptyList(), null, LocalDate(2026, 11, 3)) }
    val pay = db.budget().allSchedules().single()
    assertEquals("Weekly", pay.pattern)
    assertEquals(85000L, pay.amountCents)

    repo.change { setBill("Phone bill", 4500, "monthly", listOf("12"), null, null) }
    assertEquals(2, db.budget().allSchedules().size)
    repo.change { removeBill("Phone bill") }
    assertEquals(1, db.budget().allSchedules().size)

    assertEquals("Got it, \$850.00 paycheck counted", repo.change { confirmPayTyped(null) }!!.text)
    assertTrue(db.budget().allCheckingActivitys().single().description.startsWith("Paycheck (typed"))
    assertEquals("2026-11-03", db.budget().allPayDeposits().single().dueOn)
  }

  @Test
  fun the_budget_is_read_again_after_a_change() = runBlocking {
    assertTrue(repo.observe().first().categories.isEmpty())
    repo.change { addCategory("Fun", null, BudgetPeriod.Month) }
    assertEquals("Fun", repo.observe().first().categories.single().name)
  }
}
