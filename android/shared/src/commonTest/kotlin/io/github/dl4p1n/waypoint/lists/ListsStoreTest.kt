package io.github.dl4p1n.waypoint.lists

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.HistoryAction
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime

/**
 * The Lists page's shared writes on the database opened as the iPhone opens it (bundled SQLite), on the iPhone
 * simulator and the JVM: what each action leaves in the lists, list_entries, items and History tables, matching the
 * Android app's ListsRepository, and the bar ListsModel puts up after each, as the Android app's ListsViewModel does.
 */
class ListsStoreTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)
  private val stamp = "2026-12-08T09:30:00"

  @Test
  fun shoppingComesFirstEvenWhenEmpty() = withStore { _, store ->
    val lists = store.observe().first()
    assertEquals(listOf(Lists.SHOPPING), lists.map { it.name })
    assertEquals(Lists.SHOPPING_ID, lists[0].id)
  }

  @Test
  fun createRenameAndDeleteLists() = withStore { db, store ->
    assertEquals(Lists.NEEDS_A_NAME, store.createList("   ").problem)
    assertEquals(Lists.SHOPPING, store.createList("my shopping list").name)
    assertEquals("Packing", store.createList("  my Packing list ").name)
    val stored = assertNotNull(db.lists().findList("packing"))
    assertEquals(stamp, stored.createdAt)
    assertNull(stored.archivedAt)
    assertTrue(stored.uid.isNotEmpty())

    store.createList("Chores")
    // The name as typed, as Android and the PC say it.
    assertEquals(Lists.nameTaken("chores"), store.renameList("Packing", "chores").problem)
    assertEquals(Lists.SHOPPING_KEEPS_ITS_NAME, store.renameList("Packing", "Shopping").problem)
    assertEquals(Lists.SHOPPING_KEEPS_ITS_NAME, store.renameList("Shopping", "Errands").problem)
    assertEquals(Lists.NEEDS_A_NAME, store.renameList("Packing", " ").problem)
    assertEquals("Trip", store.renameList("Packing", "Trip").name)
    assertEquals(stored.id, db.lists().findList("Trip")?.id)

    store.addToList("Trip", listOf("Socks"))
    assertTrue(store.deleteList("trip"))
    assertEquals(stamp, db.lists().findList("Trip")?.archivedAt)
    assertFalse(store.deleteList("Trip"))
    assertEquals(listOf(Lists.SHOPPING, "Chores"), names(store))

    // Making it again brings it back, entries and all.
    assertEquals("Trip", store.createList("Trip").name)
    assertEquals(listOf("Socks"), store.list("Trip").entries.map { it.text })
  }

  @Test
  fun addTickUntickEditDeleteAndRestore() = withStore { db, store ->
    val added = store.addToList("Packing", listOf(" Sunscreen ", "sunscreen", "", "Hat"))
    assertEquals(listOf("Sunscreen", "Hat"), added.added.map { it.text })
    assertEquals("Added Sunscreen, Hat to Packing", added.message)
    store.addEntry("Packing", "  ")
    store.addEntry("Packing", "HAT")
    assertEquals(listOf("Sunscreen", "Hat"), store.list("Packing").entries.map { it.text })

    val sunscreen = store.list("Packing").entries.first { it.text == "Sunscreen" }
    store.setDone(sunscreen, true)
    val ticked = db.lists().findEntry(sunscreen.id)!!
    assertTrue(ticked.done)
    assertEquals(stamp, ticked.doneAt)
    // Checked entries go under the open ones.
    assertEquals(listOf("Hat" to false, "Sunscreen" to true), store.list("Packing").entries.map { it.text to it.done })

    // Adding a checked entry again puts it back on.
    store.addEntry("Packing", "sunscreen")
    val unticked = db.lists().findEntry(sunscreen.id)!!
    assertFalse(unticked.done)
    assertNull(unticked.doneAt)
    store.setDone(sunscreen, true)
    store.setDone(sunscreen.copy(done = true), false)
    assertFalse(db.lists().findEntry(sunscreen.id)!!.done)

    store.editEntry(sunscreen, "  Sunscreen SPF 50 ")
    assertEquals("Sunscreen SPF 50", db.lists().findEntry(sunscreen.id)!!.text)
    store.editEntry(sunscreen, " ")
    assertEquals("Sunscreen SPF 50", db.lists().findEntry(sunscreen.id)!!.text)

    val removed = assertNotNull(store.deleteEntry(sunscreen))
    assertNull(removed.deletedItem)
    assertEquals(stamp, db.lists().findEntry(sunscreen.id)!!.removedAt)
    assertNull(store.deleteEntry(sunscreen))
    assertEquals(listOf("Hat"), store.list("Packing").entries.map { it.text })
    store.restoreEntry(removed)
    assertNull(db.lists().findEntry(sunscreen.id)!!.removedAt)
    assertEquals(listOf("Sunscreen SPF 50", "Hat"), store.list("Packing").entries.map { it.text })
  }

  @Test
  fun addingSomethingCheckedOffPutsItBackAndSaysSo() = withStore { db, store ->
    store.addToList("Costco", listOf("eggs", "bread"))
    suspend fun check(text: String) = store.setDone(store.list("Costco").entries.first { it.text == text && !it.done }, true)
    check("eggs")

    val added = store.addToList("Costco", listOf("Eggs"))
    assertEquals("eggs is back on Costco", added.message)
    assertEquals(listOf("eggs"), added.back.map { it.text })
    assertTrue(added.added.isEmpty() && added.changed)
    assertEquals(listOf("eggs" to false, "bread" to false), store.list("Costco").entries.map { it.text to it.done })
    assertNull(db.lists().findEntry(added.back.single().id)!!.doneAt)

    check("eggs")
    check("bread")
    assertEquals("Added milk to Costco. eggs, bread are back on Costco", store.addToList("Costco", listOf("milk", "eggs", "bread", "EGGS")).message)
    assertEquals(3, store.list("Costco").openCount)
    val nothing = store.addToList("Costco", listOf("eggs"))
    assertEquals("Costco is ready", nothing.message)
    assertFalse(nothing.changed)
  }

  @Test
  fun aListCanTakeADeletedListsName() = withStore { db, store ->
    store.addToList("Camping", listOf("tent"))
    store.addToList("Trip", listOf("charger"))
    val deleted = db.lists().findList("Camping")!!
    store.deleteList("Camping")

    assertEquals(ListEdit("camping"), store.renameList("Trip", "camping"))
    assertEquals(listOf(Lists.SHOPPING, "camping"), names(store))
    assertEquals(listOf("charger"), store.list("camping").entries.map { it.text })
    // The deleted one keeps its entries, under the name the PC gives it: the last 8 characters of its sync uid.
    val aside = db.lists().findList("camping (deleted ${deleted.uid.substring(deleted.uid.length - 8)})")!!
    assertEquals(deleted.id, aside.id)
    assertEquals(stamp, aside.archivedAt)
    assertEquals(listOf("tent"), db.lists().entries(aside.id).map { it.text })

    // The name can be taken again after another delete.
    store.deleteList("camping")
    store.addToList("Third", listOf("map"))
    assertNull(store.renameList("Third", "Camping").problem)
    assertEquals(listOf("map"), store.list("Camping").entries.map { it.text })
  }

  @Test
  fun renamingAListThatIsGoneSaysSoAndChangesNothing() = withStore { _, store ->
    store.addToList("Camping", listOf("tent"))
    store.createList("Trip")
    store.deleteList("Camping")
    store.deleteList("Trip")

    assertEquals(ListEdit("Trip", "There's no list called Trip."), store.renameList("Trip", "Camping"))
    store.createList("Camping")
    assertEquals(listOf("tent"), store.list("Camping").entries.map { it.text })
  }

  @Test
  fun shoppingIsTheOpenShoppingItemsWithTheirHistory() = withStore { db, store ->
    val added = store.addToList("the shopping list", listOf("Oat milk", "Bananas"))
    assertEquals(Lists.SHOPPING, added.list)
    val milk = store.list(Lists.SHOPPING).entries.first()
    val item = db.items().find(milk.id)!!
    assertEquals(ItemKind.Shopping.name, item.kind)
    assertEquals("Oat milk", item.title)
    assertNull(item.dueDate)

    store.setDone(milk, true)
    assertTrue(db.items().find(milk.id)!!.done)
    assertEquals(stamp, db.items().find(milk.id)!!.doneAt)
    assertEquals(listOf("Bananas"), store.list(Lists.SHOPPING).entries.map { it.text })
    store.setDone(milk, false)
    assertFalse(db.items().find(milk.id)!!.done)
    val log = db.history().forItem(milk.id)
    assertEquals(listOf(HistoryAction.DONE, HistoryAction.REOPENED), log.map { it.action })
    assertEquals(log[0].id, log[1].undoesId)

    store.editEntry(milk, "Oat milk, two cartons")
    assertEquals("Oat milk, two cartons", db.items().find(milk.id)!!.title)
    assertEquals(stamp, db.items().find(milk.id)!!.editedAt)

    val removed = assertNotNull(store.deleteEntry(milk.copy(text = "Oat milk, two cartons")))
    assertNotNull(removed.deletedItem)
    assertTrue(db.items().find(milk.id)!!.canceled)
    assertTrue(db.history().forItem(milk.id).all { it.hidden })
    assertEquals(listOf("Bananas"), store.list(Lists.SHOPPING).entries.map { it.text })
    store.restoreEntry(removed)
    assertFalse(db.items().find(milk.id)!!.canceled)
    assertEquals(listOf("Oat milk, two cartons", "Bananas"), store.list(Lists.SHOPPING).entries.map { it.text })

    // Shopping keeps the order things were added in, whatever order is asked for.
    store.orderEntries(Lists.SHOPPING, store.list(Lists.SHOPPING).entries.map { it.id }.reversed())
    assertEquals(listOf("Oat milk, two cartons", "Bananas"), store.list(Lists.SHOPPING).entries.map { it.text })
  }

  @Test
  fun startOverAndItsUndo() = withStore { db, store ->
    store.addToList("Morning", listOf("Stretch", "Make the bed", "Water"))
    val entries = store.list("Morning").entries
    store.setDone(entries[0], true)
    store.setDone(entries[2], true)

    val started = store.startOver("morning")
    assertEquals("Morning is ready. Start with: Stretch", started.message)
    assertEquals(setOf(entries[0].id, entries[2].id), started.wasChecked.toSet())
    assertTrue(store.list("Morning").entries.none { it.done })

    store.undoStartOver("Morning", started.wasChecked)
    assertEquals(setOf("Stretch", "Water"), store.list("Morning").entries.filter { it.done }.map { it.text }.toSet())
    assertEquals(stamp, db.lists().findEntry(entries[0].id)!!.doneAt)
    assertEquals("There's no list called Nowhere.", store.startOver("Nowhere").message)
  }

  @Test
  fun listsAndEntriesKeepTheirOrder() = withStore { _, store ->
    store.createList("Alpha")
    store.createList("Beta")
    store.createList("Gamma")
    assertEquals(listOf(Lists.SHOPPING, "Alpha", "Beta", "Gamma"), names(store))
    store.orderLists(listOf(Lists.SHOPPING, "Gamma", "Alpha", "Beta"))
    assertEquals(listOf(Lists.SHOPPING, "Gamma", "Alpha", "Beta"), names(store))

    store.addToList("Alpha", listOf("One", "Two", "Three"))
    val ids = store.list("Alpha").entries.map { it.id }
    store.orderEntries("Alpha", listOf(ids[2], ids[0], ids[1]))
    assertEquals(listOf("Three", "One", "Two"), store.list("Alpha").entries.map { it.text })
  }

  @Test
  fun theModelSaysWhatHappenedWithUndo() = withStore { _, store ->
    val scope = CoroutineScope(Dispatchers.Default)
    try {
      val model = ListsModel(store, scope)
      model.state.first { it.loaded }
      assertEquals("Packing", model.createList("Packing").name)
      val id = withTimeout(5_000) { model.idOf("packing") }
      assertTrue(id != Lists.SHOPPING_ID)
      assertFalse(model.add("Packing", "  "))
      assertTrue(model.add("Packing", "Hat"))
      val hat = waitFor(model) { it.list(id)?.entries?.singleOrNull() }

      // A tick on a list of the user's own says nothing; one on Shopping says so, with Undo.
      model.setDone(hat, true).join()
      expectBar(model, null)
      model.add(Lists.SHOPPING, "Bananas")
      val bananas = waitFor(model) { it.shopping?.entries?.singleOrNull() }
      model.setDone(bananas, true).join()
      expectBar(model, "Checked off Bananas")
      model.undo()?.join()
      expectBar(model, null)
      waitFor(model) { it.shopping?.entries?.singleOrNull()?.takeIf { e -> e.text == "Bananas" } }

      // Delete and its Undo.
      model.delete(hat).join()
      expectBar(model, "Deleted Hat")
      model.undo()?.join()
      waitFor(model) { it.list(id)?.entries?.singleOrNull() }

      // Start over says where to begin; a later change takes the bar away.
      model.startOver("Packing").join()
      assertNotNull(expectBar(model, "Packing is ready. Start with: Hat")?.undo)
      model.orderLists(listOf("Packing")).join()
      expectBar(model, null)

      // Rename and delete a list, each with Undo.
      assertNull(model.renameList("Packing", "Trip").problem)
      expectBar(model, "Renamed to Trip")
      model.undo()?.join()
      waitFor(model) { it.list(id)?.takeIf { l -> l.name == "Packing" } }
      model.deleteList("Packing").join()
      expectBar(model, "Removed Packing")
      waitFor(model) { s -> s.takeIf { it.list(id) == null } }
      model.undo()?.join()
      waitFor(model) { it.list(id) }

      // ✕ takes the bar away.
      model.delete(waitFor(model) { it.list(id)?.entries?.singleOrNull() }).join()
      val first = assertNotNull(expectBar(model, "Deleted Hat"))
      model.clear(first)
      expectBar(model, null)
    } finally {
      // Wait for work under way to stop before the database closes (see BudgetModelTest).
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun theDemoListsGoIn() = withStore { _, store ->
    ListsDemo.putIn(store)
    val lists = store.observe().first()
    assertEquals(ListsDemo.lists.map { it.first }, lists.map { it.name })
    val packing = lists.first { it.name == ListsDemo.PACKING }
    assertEquals(listOf(ListsDemo.CHECKED), packing.entries.filter { it.done }.map { it.text })
    assertTrue(packing.canStartOver)
    assertEquals("Packing  ·  3 left", Lists.summaryLabel(packing.name, packing.openCount, packing.entries.size))
  }

  /** Waits for the bar to say [text], or to go when it's null, and gives it. */
  private suspend fun expectBar(model: ListsModel, text: String?): ListsBar? = withTimeout(5_000) { model.state.first { it.bar?.text == text }.bar }

  private suspend fun <T : Any> waitFor(model: ListsModel, pick: (ListsState) -> T?): T =
    withTimeout(5_000) { pick(model.state.first { pick(it) != null })!! }

  private suspend fun names(store: ListsStore): List<String> = store.observe().first().map { it.name }

  private suspend fun ListsStore.list(name: String): ListOverview = observe().first().first { Lists.same(it.name, name) }

  private fun withStore(block: suspend (WaypointDatabase, ListsStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, ListsStore(db) { now }) }
    } finally {
      db.close()
    }
  }
}
