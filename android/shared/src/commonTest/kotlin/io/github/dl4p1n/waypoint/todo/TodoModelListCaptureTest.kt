package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.lists.ListsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** "add milk to shopping" and "I want headphones for $80" typed on the iPhone's To do. All made up. */
class TodoModelListCaptureTest {
  private val now = LocalDateTime(2026, 11, 2, 10, 0, 0)

  @Test
  fun add_to_shopping_goes_on_the_list_and_undo_takes_it_off() = withModel { model, lists, _ ->
    assertTrue(model.add("add milk, eggs to shopping"))

    val bar = settled(model) { it.bar != null }.bar!!
    assertEquals("Added milk, eggs to Shopping", bar.text)
    assertEquals(listOf("milk", "eggs"), entries(lists, "Shopping"))
    assertEquals(0, model.state.value.groups.sumOf { it.rows.size })

    bar.undo!!.invoke()
    withTimeout(5_000) { lists.observe().first { all -> all.first { it.name == "Shopping" }.entries.isEmpty() } }
  }

  @Test
  fun add_to_a_list_that_exists_goes_on_it() = withModel { model, lists, _ ->
    lists.createList("Packing")
    // The page hears of a new list a moment after it's made.
    withTimeout(5_000) { model.listNames!!.first { "Packing" in it } }

    assertTrue(model.add("add socks to my packing list"))

    assertEquals("Added socks to Packing", settled(model) { it.bar != null }.bar!!.text)
    assertEquals(listOf("socks"), entries(lists, "Packing"))
  }

  @Test
  fun add_to_a_list_that_doesnt_exist_is_a_to_do_as_before() = withModel { model, _, _ ->
    assertTrue(model.add("add socks to camping"))

    val added = settled(model) { state -> state.groups.sumOf { it.rows.size } == 1 }
    assertEquals(listOf("Add socks to camping"), added.groups.flatMap { it.rows }.map { it.title })
  }

  @Test
  fun i_want_something_for_a_price_waits_on_the_wait_list_and_undo_takes_it_off() = withModel { model, _, budget ->
    assertTrue(model.add("I want headphones for $80"))

    val bar = settled(model) { it.bar != null }.bar!!
    assertEquals("headphones is on the wait list for 48 hours", bar.text)
    val wait = budget.snapshot().waitList.single()
    assertEquals("headphones" to 8_000L, wait.description to wait.priceCents)
    assertEquals(0, model.state.value.groups.sumOf { it.rows.size })

    bar.undo!!.invoke()
    assertEquals("Took headphones off the wait list", settled(model) { it.bar?.undo == null && it.bar != null }.bar!!.text)
    assertEquals(0, budget.snapshot().waitList.size)
  }

  private suspend fun entries(lists: ListsStore, name: String) = lists.observe().first().first { it.name == name }.entries.map { it.text }

  private suspend fun settled(model: TodoModel, ready: (TodoState) -> Boolean): TodoState = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

  private fun withModel(block: suspend (TodoModel, ListsStore, BudgetStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val doses = DoseStore(db, { now }, store)
        val lists = ListsStore(db) { now }
        val budget = BudgetStore(db, { now }, TimeZone.UTC)
        val model = TodoModel(store, doses, CoroutineScope(coroutineContext + job), lists = lists, budget = budget) { now.date }
        try {
          block(model, lists, budget)
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
