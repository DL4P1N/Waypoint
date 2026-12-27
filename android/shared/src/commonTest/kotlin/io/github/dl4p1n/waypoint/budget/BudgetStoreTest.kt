package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.find.FindStore
import io.github.dl4p1n.waypoint.find.FoundPage
import io.github.dl4p1n.waypoint.find.FoundTarget
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * The Budget page's shared reads and writes on the database as the iPhone opens it, on the iPhone simulator and the
 * JVM: what BudgetOps says to write lands in the budget tables as both phones leave it. All
 * the data is made up.
 */
class BudgetStoreTest {
  // A Tuesday.
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)
  private val zone = TimeZone.of("America/Denver")

  @Test
  fun a_purchase_added_shows_on_the_page_and_can_be_taken_back() = withStore { db, store ->
    assertEquals("Added Groceries with \$400.00 a month", store.change { addCategory("Groceries", 40000, BudgetPeriod.Month) }!!.text)
    val reply = store.change { addExpense("Made up market", 1250, "Groceries", now.date) }!!
    assertEquals("Added \$12.50 for Made up market", reply.text)
    val id = assertNotNull(reply.itemId)

    val row = db.budget().allExpenses().single()
    assertEquals("Made up market", row.title)
    assertEquals("2026-12-08", row.dueDate)
    assertEquals(1250L, row.amountCents)
    assertEquals("Groceries", row.category)
    assertEquals("2026-12-08T09:30:00", row.createdAt)

    val page = store.observePage(LocalDate(2026, 12, 1)).first()
    val groceries = page.month.single { it.name == "Groceries" }
    assertEquals(1250L, groceries.monthCents)
    assertEquals(listOf("Made up market"), groceries.rows.map { it.title })
    assertEquals(PurchasePlace(LocalDate(2026, 12, 1), "Groceries"), store.place(id))

    assertEquals("Took it back off the budget", store.change { takeBack(id) }!!.text)
    assertTrue(db.budget().allExpenses().single().canceled)
    assertNull(store.place(id))
  }

  @Test
  fun settings_and_balances_are_written_as_the_android_app_writes_them() = withStore { db, store ->
    store.change { setDefaultWaitHours("24") }
    assertEquals("24", store.snapshot().preferences["wait_hours"])
    assertEquals("pref:wait_hours", db.evening().preference("pref:wait_hours")!!.uid)

    assertEquals("Added Northwind checking at \$900.00", store.change { addAccount("Northwind checking", AccountKind.Checking, 90000) }!!.text)
    val account = db.budget().allAccounts().single()
    assertEquals("2026-12-08", account.updatedOn)
    // The moment it was set, in the PC's round-trip form with the zone's offset then.
    assertEquals("2026-12-08T09:30:00.0000000-07:00", account.setAt)
    assertEquals(90000L, store.snapshot().accounts.single().balanceCents)
  }

  @Test
  fun a_removed_account_leaves_the_table_and_undo_puts_it_back_where_it_stood() = withStore { db, store ->
    store.change { addAccount("Northwind checking", AccountKind.Checking, 90000) }
    store.change { addAccount("Contoso Card", AccountKind.Card, 40000) }
    store.change { addAccount("Lucerne savings", AccountKind.Savings, 20000) }
    store.change { setCardLimit("Contoso Card", 200000, "9", "20") }
    val before = db.budget().allAccounts().single { it.name == "Contoso Card" }

    val reply = store.change { removeAccount("Contoso Card") }!!
    assertEquals("Removed Contoso Card. Its purchases stay.", reply.text)
    assertEquals(listOf("Northwind checking", "Lucerne savings"), db.budget().allAccounts().sortedBy { it.position }.map { it.name })

    assertEquals("Put Contoso Card back", store.change(reply.undo!!)!!.text)
    val back = db.budget().allAccounts().single { it.name == "Contoso Card" }
    assertEquals(listOf("Northwind checking", "Contoso Card", "Lucerne savings"), db.budget().allAccounts().sortedBy { it.position }.map { it.name })
    assertEquals(listOf(before.balanceCents, before.limitCents, before.closeDay?.toLong(), before.autopayDay?.toLong()), listOf(back.balanceCents, back.limitCents, back.closeDay?.toLong(), back.autopayDay?.toLong()))
    // Undo twice adds nothing more.
    assertEquals("There's already an account called Contoso Card.", store.change(reply.undo!!)!!.text)
    assertEquals(3, db.budget().allAccounts().size)
  }

  @Test
  fun undo_after_a_merchants_change_puts_back_each_category_and_its_rule_deleted_ones_too() = withStore { db, store ->
    for (name in listOf("Food", "Fun", "Gifts")) store.change { addCategory(name, null, BudgetPeriod.Month) }
    val today = LocalDate(2026, 12, 8)
    val first = store.change { addExpense("LANTERN CO #12", 1800, "Food", today) }!!.itemId!!
    val gone = store.change { addExpense("LANTERN CO #14", 900, "Gifts", today) }!!.itemId!!
    store.change { addExpense("Lantern Co", 700, null, today) }
    store.change { deletePurchase(gone) }
    val before = db.budget().allExpenses().map { it.category }

    // The deleted one moves too, in case it's put back, but isn't counted: Budget doesn't show it.
    val reply = store.change { categorizeMerchant(first, "Fun") }!!
    assertEquals("Lantern Co now counts as Fun (2 moved)", reply.text)
    assertEquals(listOf("Fun", "Fun", "Fun"), db.budget().allExpenses().map { it.category })

    assertEquals("Lantern Co is back as it was", store.change(reply.undo!!)!!.text)
    assertEquals(before, db.budget().allExpenses().map { it.category })
    assertTrue(db.budget().allMerchantRules().isEmpty(), "it had no rule before")

    // With a rule before, Undo puts that one back.
    store.change { categorizeMerchant(first, "Gifts") }
    val again = store.change { categorizeMerchant(first, "Fun") }!!
    store.change(again.undo!!)
    assertEquals(listOf("lantern co" to "Gifts"), db.budget().allMerchantRules().map { it.match to it.category })
  }

  @Test
  fun reading_todays_page_keeps_net_worth_for_the_day_and_one_row_a_day() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    var at = now
    val month = LocalDate(2026, 12, 1)
    try {
      runBlocking {
        val store = BudgetStore(db, { at }, zone)
        // Nothing is kept while there are no accounts.
        store.observePage(month).first()
        assertTrue(db.budget().allNetWorthSnapshots().isEmpty())

        store.change { addAccount("Northwind checking", AccountKind.Checking, 90000) }
        store.change { addAccount("Contoso Card", AccountKind.Card, 40000) }
        store.observePage(month).first()
        val first = db.budget().allNetWorthSnapshots().single()
        assertEquals(listOf<Any>("2026-12-08", 90000L, 40000L), listOf<Any>(first.day, first.assetsCents, first.owedCents))
        assertEquals("{\"Northwind checking\":90000,\"Contoso Card\":40000}", first.parts)

        // Reading again writes nothing, and neither does the PC's row for the day, which escapes its text another way.
        store.observePage(month).first()
        assertEquals(first, db.budget().allNetWorthSnapshots().single())
        val pcs = first.copy(parts = "{\"Northwind checking\": 90000, \"Contoso Card\": 40000}")
        db.budget().updateNetWorthSnapshot(pcs)
        val kept = db.budget().allNetWorthSnapshots().single()
        store.observePage(month).first()
        assertEquals(kept, db.budget().allNetWorthSnapshots().single())

        // A balance set later the same day changes that day's row, and the next day gets its own.
        store.change { setBalance("Northwind checking", 95000) }
        store.observePage(month).first()
        val second = db.budget().allNetWorthSnapshots().single()
        assertEquals(listOf(first.id, 95000L, 40000L), listOf(second.id, second.assetsCents, second.owedCents))

        at = LocalDateTime(2026, 12, 9, 8, 0, 0)
        val page = store.observePage(month).first()
        assertEquals(listOf("2026-12-08", "2026-12-09"), db.budget().allNetWorthSnapshots().map { it.day })
        assertEquals(2, store.snapshot().netWorthSnapshots.size)
        assertNotNull(page)
      }
    } finally {
      db.close()
    }
  }

  @Test
  fun a_repeating_to_do_with_an_amount_on_the_pc_is_a_bill_in_the_phones_forecast() = withStore { db, store ->
    store.change { addAccount("Northwind checking", AccountKind.Checking, 200000) }
    db.items().insert(ItemEntity(kind = "Task", title = "Pay made-up rent", dueDate = "2026-12-15", recurrence = "Month/15/", uid = "made-up-rent"))
    db.items().insert(ItemEntity(kind = "Task", title = "Water the plants", dueDate = "2026-12-10", recurrence = "Week/1/", uid = "made-up-plants"))
    assertEquals(listOf<Long?>(null, null), store.snapshot().openItems.map { it.amountCents })
    val before = store.ask { checkAffordable(120000, null) }.text

    // The PC's amount arrives through sync, which holds it for the phone since items have no column for one.
    db.exec("INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES ('items', 'made-up-rent', 'money', '0001765000000000-0000-a1a1a1a1', NULL, ?)", "{\"amount_cents\":90000,\"category\":null}")
    db.exec("INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES ('items', 'made-up-plants', 'money', '0001765000000000-0000-a1a1a1a1', NULL, ?)", "{\"category\":null}")

    assertEquals(listOf<Long?>(90000L, null), store.snapshot().openItems.sortedBy { it.id }.map { it.amountCents })
    // The $900 due on the 15th now comes out of what the forecast has to spend.
    val after = store.ask { checkAffordable(120000, null) }.text
    assertTrue(before != after, "$before / $after")
  }

  @Test
  fun a_card_export_imports_once_and_find_anywhere_finds_its_purchases() = withStore { db, store ->
    val file = StatementFile.read("contoso-card.csv", RepoFiles.text("shared/budget/import/contoso-card.csv").encodeToByteArray())
    val first = store.importStatements(listOf(file))
    assertTrue(first.reply.startsWith("Added "), first.reply)
    val imported = db.budget().allExpenses()
    assertTrue(imported.isNotEmpty())
    assertTrue(imported.all { it.importKey != null && it.uid.isNotEmpty() })

    // The same file again adds nothing new.
    store.importStatements(listOf(file))
    assertEquals(imported.map { it.importKey }, db.budget().allExpenses().map { it.importKey })

    // A file that couldn't be opened is said, and doesn't stop the others.
    val mixed = store.importStatements(listOf(StatementFile.unreadable("made-up.csv"), file))
    assertTrue(mixed.reply.contains("made-up.csv couldn't be opened."), mixed.reply)

    val find = FindStore(db, ListsStore(db) { now }, readPurchases = store::purchaseSearch)
    assertTrue(find.hasBudget)
    val found = find.look("kettle")
    assertEquals(FoundPage.Budget, found.searched.last())
    val cafe = found.found.single()
    assertEquals(FoundPage.Budget, cafe.page)
    assertEquals(FoundTarget.Purchase(imported.single { it.title.contains("KETTLE") }.id), cafe.target)
  }

  @Test
  fun a_file_without_years_imported_again_after_New_Year_counts_once() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    var at = LocalDateTime(2026, 12, 31, 12, 0, 0)
    try {
      runBlocking {
        val store = BudgetStore(db, { at }, zone)
        val file = StatementFile.read("card.csv", "Transaction Date,Description,Amount\n01/02,CORNER SHOP,25.00\n".encodeToByteArray())
        store.importStatements(listOf(file))
        at = LocalDateTime(2027, 1, 1, 12, 0, 0)
        store.importStatements(listOf(file))
        assertEquals(listOf<String?>("2026-01-02"), db.budget().allExpenses().map { it.dueDate })
      }
    } finally {
      db.close()
    }
  }

  @Test
  fun a_paycheck_typed_after_the_balance_was_set_that_day_stays_counted_once_its_deposit_is_imported() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    var at = now
    try {
      runBlocking {
        val store = BudgetStore(db, { at }, zone)
        store.change { setPaySchedule("biweekly", emptyList(), 120000, now.date) }
        store.change { addAccount("Northwind checking", AccountKind.Checking, 50000) }
        at = LocalDateTime(2026, 12, 8, 10, 30, 0)
        store.change { confirmPayTyped(115000) }
        val file = StatementFile.read(
          "checking.csv",
          "Date,Details,Amount,Balance\n12/08/2026,PINECREST CLINIC PAYROLL,\"1,180.00\",1680.00\n".encodeToByteArray(),
        )
        store.importStatements(listOf(file))
        store.importStatements(listOf(file))
        assertEquals(
          listOf("typed|Paycheck|2026-12-08" to 118000L),
          db.budget().allCheckingActivitys().filter { it.importKey.startsWith("typed|") }.map { it.importKey to it.cents },
        )
        assertEquals(168000L, BudgetBook(store.snapshot(), zone, null).currentAccounts(at.date).single().balanceCents)
      }
    } finally {
      db.close()
    }
  }

  @Test
  fun too_big_a_file_is_not_read() {
    val file = StatementFile.read("huge.csv", ByteArray(StatementText.MAX_BYTES.toInt() + 1))
    assertNull(file.text)
    assertEquals(StatementText.tooBig("huge.csv"), file.problem)
    assertFalse(StatementFile.read("small.csv", "Date,Amount".encodeToByteArray()).text.isNullOrEmpty())
  }

  private fun withStore(block: suspend (WaypointDatabase, BudgetStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, BudgetStore(db, { now }, zone)) }
    } finally {
      db.close()
    }
  }
}
