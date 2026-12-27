package io.github.dl4p1n.waypoint.todo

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

/** "add milk to shopping" typed on the iPhone's To do, which its empty lists suggest. All made up. */
class TodoModelListCaptureTest {
  private val now = LocalDateTime(2026, 11, 2, 10, 0, 0)

  @Test
  fun add_to_shopping_goes_on_the_list_and_undo_takes_it_off() = withModel { model, lists ->
    assertTrue(model.add("add milk, eggs to shopping"))

    val bar = settled(model) { it.bar != null }.bar!!
    assertEquals("Added milk, eggs to Shopping", bar.text)
    assertEquals(listOf("milk", "eggs"), entries(lists, "Shopping"))
    assertEquals(0, model.state.value.groups.sumOf { it.rows.size })

    bar.undo!!.invoke()
    withTimeout(5_000) { lists.observe().first { all -> all.first { it.name == "Shopping" }.entries.isEmpty() } }
  }

  @Test
  fun add_to_a_list_that_exists_goes_on_it() = withModel { model, lists ->
    lists.createList("Packing")
    // The page hears of a new list a moment after it's made.
    withTimeout(5_000) { model.listNames!!.first { "Packing" in it } }

    assertTrue(model.add("add socks to my packing list"))

    assertEquals("Added socks to Packing", settled(model) { it.bar != null }.bar!!.text)
    assertEquals(listOf("socks"), entries(lists, "Packing"))
  }

  @Test
  fun add_to_a_list_that_doesnt_exist_is_a_to_do_as_before() = withModel { model, _ ->
    assertTrue(model.add("add socks to camping"))

    val added = settled(model) { state -> state.groups.sumOf { it.rows.size } == 1 }
    assertEquals(listOf("Add socks to camping"), added.groups.flatMap { it.rows }.map { it.title })
  }

  private suspend fun entries(lists: ListsStore, name: String) = lists.observe().first().first { it.name == name }.entries.map { it.text }

  private suspend fun settled(model: TodoModel, ready: (TodoState) -> Boolean): TodoState = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

  private fun withModel(block: suspend (TodoModel, ListsStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val doses = DoseStore(db, { now }, store)
        val lists = ListsStore(db) { now }
        val model = TodoModel(store, doses, CoroutineScope(coroutineContext + job), lists = lists) { now.date }
        try {
          block(model, lists)
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
