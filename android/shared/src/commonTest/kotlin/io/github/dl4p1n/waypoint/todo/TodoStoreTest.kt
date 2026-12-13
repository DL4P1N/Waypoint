package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime

/**
 * To do's shared writes on the database opened as the iPhone opens it (bundled SQLite), on the iPhone simulator and
 * the JVM: what each action leaves in the items and History tables, matching the Android app's TodoRepository.
 */
class TodoStoreTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)

  @Test
  fun addFinishReopenRenameAndDelete() = withStore { db, store ->
    val added = assertNotNull(store.add("  Call the dentist  "))
    assertEquals("Call the dentist", added.title)
    assertEquals(ItemKind.Task.name, added.kind)
    assertNull(added.dueDate)
    assertNull(added.body)
    assertTrue(added.uid.isNotEmpty())
    assertNull(store.add("   "))

    assertNotNull(store.finish(added.id))
    val done = store.find(added.id)!!
    assertTrue(done.done)
    assertEquals("2026-12-08T09:30:00", done.doneAt)
    // A second Done does nothing.
    assertNull(store.finish(added.id))

    assertNotNull(store.reopen(added.id))
    val reopened = store.find(added.id)!!
    assertFalse(reopened.done)
    assertNull(reopened.doneAt)
    val log = db.history().forItem(added.id)
    assertEquals(listOf(HistoryAction.DONE, HistoryAction.REOPENED), log.map { it.action })
    assertEquals(log[0].id, log[1].undoesId)

    val renamed = assertNotNull(store.rename(added.id, "Call the dentist back"))
    assertEquals("Call the dentist back", renamed.title)
    assertEquals("2026-12-08T09:30:00", renamed.editedAt)

    val deleted = assertNotNull(store.delete(added.id))
    assertTrue(deleted.wasOpen)
    val gone = store.find(added.id)!!
    assertTrue(gone.canceled && gone.done)
    assertTrue(TodoRows.visible(store.observe().first(), now.date, hideDone = false).isEmpty())
    assertTrue(db.history().forItem(added.id).all { it.hidden })

    store.undoDelete(deleted)
    val back = store.find(added.id)!!
    assertFalse(back.canceled || back.done)
    assertEquals(listOf("Call the dentist back"), TodoRows.visible(store.observe().first(), now.date, hideDone = false).map { it.title })
  }

  @Test
  fun aLongLineIsTitledByItsFirstSentence() = withStore { _, store ->
    val text = "Ask about the lab schedule. " + "The rest of this is a long note that goes on for quite a while ".repeat(3)
    val added = assertNotNull(store.add(text))
    assertEquals("Ask about the lab schedule.", added.title)
    assertEquals(text.trim(), added.body)
  }

  @Test
  fun aRepeatingItemIsLeftForAndroid() = withStore { _, store ->
    val id = store.insert(ItemEntity(kind = ItemKind.Task.name, title = "Water the plants", dueDate = "2026-12-08", recurrence = "Week/1/"))
    assertNull(store.finish(id))
    assertFalse(store.find(id)!!.done)
  }

  @Test
  fun theModelListsTheDemoItems() = withStore { _, store ->
    TodoDemo.items(now.date).forEach { store.insert(it) }
    val rows = store.observe().first()
    val groups = TodoRows.byDay(TodoRows.visible(rows, now.date, hideDone = false), now.date)
    assertEquals(listOf("Overdue", "Today", "Tomorrow", "Thursday", "No date"), groups.map { it.label })
    assertEquals(listOf("Study group"), groups[1].scheduled.map { it.title })
  }

  @Test
  fun itemsLastAcrossOpenings() {
    val place = databaseTestPlace() ?: return
    runBlocking {
      val first = waypointDatabaseBuilder(place).build()
      try {
        TodoStore(first) { now }.add("Kept for next time")
      } finally {
        first.close()
      }
      val second = waypointDatabaseBuilder(place).build()
      try {
        assertEquals(listOf("Kept for next time"), TodoStore(second) { now }.observe().first().map { it.title })
      } finally {
        second.close()
      }
    }
  }

  private fun withStore(block: suspend (WaypointDatabase, TodoStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, TodoStore(db) { now }) }
    } finally {
      db.close()
    }
  }
}
