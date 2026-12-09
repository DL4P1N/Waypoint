package io.github.dl4p1n.waypoint.widget

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.WidgetLine
import io.github.dl4p1n.waypoint.core.WidgetRows
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncRoomTesting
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

/** A widget box finishes its item as To do's box does: History, the list, and a change for sync. */
@RunWith(AndroidJUnit4::class)
class WidgetToggleTest {
  private val today = LocalDate.of(2026, 12, 9)
  private var now: LocalDateTime = today.atTime(9, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var todo: TodoRepository

  @Before
  fun open() {
    db = SyncRoomTesting.memory()
    SyncRoomTesting.turnOn(db, "77d0e1aa", 1796745900000)
    todo = TodoRepository(db, Now { now })
  }

  @After fun close() = db.close()

  private fun closeStamp(uid: String): String? =
    db.openHelper.writableDatabase.query("SELECT stamp FROM sync_fields WHERE table_name = 'items' AND uid = ? AND grp = 'close'", arrayOf<Any?>(uid)).use {
      if (it.moveToFirst()) it.getString(0) else null
    }

  @Test
  fun the_box_finishes_the_item_and_a_second_tap_puts_it_back() = runTest {
    val item = todo.add(Item(0, ItemKind.Task, "Water the made-up plants", today))
    val uid = db.items().find(item.id)!!.uid

    assertTrue(ToggleDone.toggle(todo, item.id))
    assertTrue(todo.find(item.id)!!.done)
    assertNotNull("the change is stamped for sync", closeStamp(uid))
    assertEquals("Done", db.history().forItem(item.id).last().action)
    val line = WidgetRows.lines(todo.observeList().first(), today, hideDone = false).filterIsInstance<WidgetLine.Row>().single()
    assertTrue("it stays crossed out on the widget", line.item.done)

    assertTrue(ToggleDone.toggle(todo, item.id))
    assertFalse(todo.find(item.id)!!.done)
    assertFalse(ToggleDone.toggle(todo, 999))
  }
}
