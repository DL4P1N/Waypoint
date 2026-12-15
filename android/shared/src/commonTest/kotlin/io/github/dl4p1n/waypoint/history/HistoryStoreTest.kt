package io.github.dl4p1n.waypoint.history

import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.HistoryEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime

/** History's shared reads and changes on the database as the iPhone opens it, as the Android app's HistoryRepository does them. */
class HistoryStoreTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)

  @Test
  fun a_finished_item_shows_and_its_box_puts_it_back() = withStore { db, todo, history ->
    val item = todo.add("Water the made up plants")!!
    todo.finish(item.id)
    val done = history.observe(HistoryFilter.All).first().single()
    assertEquals(HistoryRow(done.id, item.id, HistoryAction.DONE, "Water the made up plants", now, canReopen = true), done)
    assertEquals("Done Dec 8", done.details)
    assertEquals(listOf(done), history.observe(HistoryFilter.Done, "PLANTS").first())
    assertTrue(history.observe(HistoryFilter.Done, "laundry").first().isEmpty())
    assertTrue(history.observe(HistoryFilter.Canceled).first().isEmpty())

    assertTrue(history.reopen(done))
    assertFalse(todo.find(item.id)!!.done)
    // The close was undone, so All has nothing, and Reopened has the reopen.
    assertTrue(history.observe(HistoryFilter.All).first().isEmpty())
    val reopened = history.observe(HistoryFilter.Reopened).first().single()
    assertFalse(reopened.struck)
    assertFalse(history.reopen(done.copy(canReopen = false)))
  }

  @Test
  fun delete_takes_the_item_off_the_list_and_undo_brings_both_back() = withStore { db, todo, history ->
    val item = todo.add("Made up errand")!!
    todo.finish(item.id)
    val row = history.observe(HistoryFilter.All).first().single()
    val deleted = assertNotNull(history.delete(row))
    assertTrue(todo.find(item.id)!!.canceled)
    assertTrue(history.observe(HistoryFilter.All).first().isEmpty())

    history.undoDelete(deleted)
    assertFalse(todo.find(item.id)!!.canceled)
    assertEquals(listOf(row.id), history.observe(HistoryFilter.All).first().map { it.id })
  }

  @Test
  fun a_gone_items_history_is_only_hidden() = withStore { db, _, history ->
    db.history().insert(HistoryEntity(happenedAt = "2026-12-07T18:05:00", action = HistoryAction.DONE, itemId = 404, kind = "Task", title = "Made up gone task"))
    val row = history.observe(HistoryFilter.All).first().single()
    assertFalse(row.canReopen)
    val deleted = assertNotNull(history.delete(row))
    assertFalse(deleted.wasOpen)
    assertTrue(history.observe(HistoryFilter.All).first().isEmpty())
    history.undoDelete(deleted)
    assertEquals(listOf("Made up gone task"), history.observe(HistoryFilter.All).first().map { it.title })
  }

  private fun withStore(block: suspend (WaypointDatabase, TodoStore, HistoryStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val todo = TodoStore(db) { now }
      runBlocking { block(db, todo, HistoryStore(db, todo)) }
    } finally {
      db.close()
    }
  }
}
