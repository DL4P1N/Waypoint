package io.github.dl4p1n.waypoint.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListCapture
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Lists page's data against a real Room database in memory, with a fixed clock. Made-up lists only. */
@RunWith(AndroidJUnit4::class)
class ListsRepositoryTest {
  private val now: LocalDateTime = LocalDate.of(2026, 11, 2).atTime(10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository
  private lateinit var lists: ListsRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    todo = TodoRepository(db, Now { now })
    lists = ListsRepository(db, todo, Now { now })
  }

  @After fun close() = db.close()

  private suspend fun overview(): List<ListOverview> = lists.observeOverview().first()

  private suspend fun list(name: String): ListOverview = overview().first { it.name == name }

  private suspend fun texts(name: String) = list(name).entries.map { it.text to it.done }

  @Test
  fun shopping_comes_first_even_when_empty_then_the_lists_by_name_until_moved() = runTest {
    lists.createList("Packing")
    lists.createList("my camping list")

    assertEquals(listOf(Lists.SHOPPING, "camping", "Packing"), overview().map { it.name })

    lists.orderLists(listOf(Lists.SHOPPING, "Packing", "camping"))
    lists.createList("Errands")

    assertEquals(listOf(Lists.SHOPPING, "Packing", "camping", "Errands"), overview().map { it.name })
  }

  @Test
  fun a_shopping_entry_is_a_shopping_item_that_never_shows_on_to_do() = runTest {
    lists.addEntry(Lists.SHOPPING, "Oat milk")

    val entry = list(Lists.SHOPPING).entries.single()
    assertEquals(ItemKind.Shopping, todo.find(entry.id)!!.kind)
    assertTrue(todo.observeList().first().isEmpty())
  }

  @Test
  fun checking_off_shopping_is_the_items_done_with_history_and_unchecking_brings_it_back() = runTest {
    lists.addEntry(Lists.SHOPPING, "Oat milk")
    val entry = list(Lists.SHOPPING).entries.single()

    lists.setDone(entry, true)

    assertTrue(list(Lists.SHOPPING).entries.isEmpty())
    assertEquals(listOf(HistoryAction.DONE), db.history().forItem(entry.id).map { it.action })

    lists.setDone(entry, false)

    assertEquals(listOf("Oat milk" to false), texts(Lists.SHOPPING))
  }

  @Test
  fun adding_skips_whats_there_and_puts_a_checked_entry_back_on() = runTest {
    lists.addToList("Packing", listOf("Sunscreen", "Hat"))
    lists.setDone(list("Packing").entries.first { it.text == "Hat" }, true)

    lists.addEntry("Packing", "sunscreen")
    lists.addEntry("Packing", "hat")
    lists.addEntry("Packing", "  ")

    assertEquals(listOf("Sunscreen" to false, "Hat" to false), texts("Packing"))
  }

  @Test
  fun checked_entries_sit_under_the_open_ones() = runTest {
    lists.addToList("Packing", listOf("Sunscreen", "Hat", "Map"))
    lists.setDone(list("Packing").entries.first(), true)

    assertEquals(listOf("Hat" to false, "Map" to false, "Sunscreen" to true), texts("Packing"))
    assertEquals("Packing  ·  2 left", lists.observeSummaries().first().first { it.name == "Packing" }.label)
    assertEquals(Lists.SHOPPING, lists.observeSummaries().first().first().label)
  }

  @Test
  fun start_over_unchecks_everything_and_undo_checks_the_same_again() = runTest {
    lists.addToList("Morning routine", listOf("Make the bed", "Stretch", "Water"))
    val routine = list("Morning routine").entries
    lists.setDone(routine[0], true)
    lists.setDone(routine[2], true)

    val started = lists.startOver("Morning routine")

    assertEquals("Morning routine is ready. Start with: Make the bed", started.message)
    assertTrue(list("Morning routine").entries.none { it.done })

    lists.undoStartOver("Morning routine", started.wasChecked)

    assertEquals(listOf("Stretch" to false, "Make the bed" to true, "Water" to true), texts("Morning routine"))
  }

  @Test
  fun rename_says_why_it_cant_and_keeps_the_list() = runTest {
    lists.createList("Packing")
    lists.createList("Errands")

    assertEquals(ListEdit("Packing", Lists.NEEDS_A_NAME), lists.renameList("Packing", "  "))
    assertEquals(ListEdit("Packing", Lists.SHOPPING_KEEPS_ITS_NAME), lists.renameList("Packing", "shopping"))
    assertEquals(ListEdit(Lists.SHOPPING, Lists.SHOPPING_KEEPS_ITS_NAME), lists.renameList(Lists.SHOPPING, "Groceries"))
    assertEquals(ListEdit("Packing", "The name errands is already used."), lists.renameList("Packing", "errands"))

    val id = list("Packing").id
    assertEquals(ListEdit("Trip"), lists.renameList("Packing", "Trip"))
    assertEquals(id, list("Trip").id)
    assertEquals(ListEdit("trip"), lists.renameList("Trip", "trip"))
  }

  @Test
  fun a_deleted_list_comes_back_with_its_entries_when_made_again() = runTest {
    lists.addToList("Packing", listOf("Sunscreen"))

    assertTrue(lists.deleteList("Packing"))
    assertFalse(lists.deleteList("Packing"))
    assertTrue(overview().none { it.name == "Packing" })

    assertEquals(ListEdit("Packing"), lists.createList("packing"))
    assertEquals(listOf("Sunscreen" to false), texts("Packing"))
    assertEquals(ListEdit("", Lists.NEEDS_A_NAME), lists.createList(" "))
  }

  @Test
  fun a_deleted_entry_comes_back_where_it_was() = runTest {
    lists.addToList("Packing", listOf("Sunscreen", "Hat", "Map"))
    lists.addEntry(Lists.SHOPPING, "Oat milk")

    val hat = lists.deleteEntry(list("Packing").entries[1])!!
    val milk = lists.deleteEntry(list(Lists.SHOPPING).entries.single())!!
    assertEquals(listOf("Sunscreen" to false, "Map" to false), texts("Packing"))
    assertTrue(list(Lists.SHOPPING).entries.isEmpty())

    lists.restoreEntry(hat)
    lists.restoreEntry(milk)
    assertEquals(listOf("Sunscreen" to false, "Hat" to false, "Map" to false), texts("Packing"))
    assertEquals(listOf("Oat milk" to false), texts(Lists.SHOPPING))
  }

  @Test
  fun entries_keep_the_order_they_were_moved_into_and_new_ones_go_last() = runTest {
    lists.addToList("Packing", listOf("Sunscreen", "Hat", "Map"))
    val ids = list("Packing").entries.map { it.id }

    lists.orderEntries("Packing", listOf(ids[2], ids[0], ids[1]))
    lists.addEntry("Packing", "Snacks")

    assertEquals(listOf("Map", "Sunscreen", "Hat", "Snacks"), list("Packing").entries.map { it.text })
  }

  @Test
  fun editing_changes_the_words_on_any_list() = runTest {
    lists.addToList("Packing", listOf("Sunscren"))
    lists.addEntry(Lists.SHOPPING, "Oat mlk")

    lists.editEntry(list("Packing").entries.single(), " Sunscreen ")
    lists.editEntry(list(Lists.SHOPPING).entries.single(), "Oat milk")

    assertEquals(listOf("Sunscreen" to false), texts("Packing"))
    assertEquals(listOf("Oat milk" to false), texts(Lists.SHOPPING))
  }

  @Test
  fun a_capture_adds_says_so_and_undo_takes_it_off() = runTest {
    val bought = lists.addFromCapture(ListCapture(Lists.SHOPPING, listOf("milk", "eggs"), buying = true))
    assertEquals("Added milk and eggs to Shopping", bought.message)

    lists.createList("Packing")
    val packed = lists.addFromCapture(ListCapture("Packing", listOf("sunscreen", "hat")))
    assertEquals("Added sunscreen, hat to Packing", packed.message)
    assertEquals("Packing is ready", lists.addFromCapture(ListCapture("Packing", listOf("Hat"))).message)

    lists.undoAdd(bought)
    lists.undoAdd(packed)

    assertTrue(list(Lists.SHOPPING).entries.isEmpty())
    assertTrue(list("Packing").entries.isEmpty())
  }

  @Test
  fun list_rows_are_ready_to_sync() = runTest {
    lists.addToList("Packing", listOf("Sunscreen"))

    val stored = db.lists().findList("Packing")
    assertNotNull(stored)
    assertTrue(stored!!.uid.isNotEmpty() && stored.changedAt.isNotEmpty())
    val entry = db.lists().entries(stored.id).single()
    assertTrue(entry.uid.isNotEmpty() && entry.changedAt.isNotEmpty())
  }

  @Test
  fun a_capture_puts_back_what_was_checked_off_and_undo_checks_it_again() = runTest {
    lists.addToList("Costco", listOf("eggs", "bread"))
    lists.setDone(list("Costco").entries.first { it.text == "eggs" }, true)

    val back = lists.addFromCapture(ListCapture("Costco", listOf("milk", "Eggs")))
    assertEquals("Added milk to Costco. eggs is back on Costco", back.message)
    assertEquals(listOf("eggs" to false, "bread" to false, "milk" to false), texts("Costco"))

    lists.undoAdd(back)
    assertEquals(listOf("bread" to false, "eggs" to true), texts("Costco"))
  }

  @Test
  fun a_list_can_take_a_deleted_lists_name() = runTest {
    lists.addToList("Camping", listOf("tent"))
    lists.addToList("Trip", listOf("charger"))
    val deleted = db.lists().findList("Camping")!!
    lists.deleteList("Camping")

    assertEquals(ListEdit("Camping"), lists.renameList("Trip", "Camping"))
    assertEquals(listOf("charger" to false), texts("Camping"))
    assertEquals(deleted.id, db.lists().findList("Camping (deleted ${deleted.uid.takeLast(8)})")!!.id)
    assertEquals(ListEdit("Trip", "There's no list called Trip."), lists.renameList("Trip", "Errands"))
  }
}
