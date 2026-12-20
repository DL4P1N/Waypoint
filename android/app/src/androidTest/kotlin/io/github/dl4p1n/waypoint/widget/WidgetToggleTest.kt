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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import java.time.LocalTime
import kotlinx.datetime.toKotlinLocalDate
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

  @Test
  fun the_box_of_a_dose_is_its_took_it() = runTest {
    val doses = DoseRepository(db, Now { now })
    val item = todo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today, LocalTime.of(8, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    doses.setDose(item.id, true)

    assertTrue(ToggleDone.toggle(todo, item.id, doses))

    assertEquals(listOf(today.toKotlinLocalDate()), doses.taken(item.id).map { it.dueOn })
    assertEquals("on to tomorrow's", today.plusDays(1), todo.find(item.id)!!.dueDate)
  }

  /** A widget that's showing reads its rows again after each tap, so a tick shows and a second tap isn't a reopen. */
  @Test
  fun the_rows_a_showing_widget_reads_follow_each_tap() = runBlocking {
    val item = todo.add(Item(0, ItemKind.Task, "Water the made-up plants", today))
    val rows = UpNextWidget.rows(todo, hideDone = { false })
    fun done(lines: List<WidgetLine>) = lines.filterIsInstance<WidgetLine.Row>().single().item.done

    assertFalse(done(rows.first()))
    val seen = mutableListOf<Boolean>()
    val showing = launch(Dispatchers.Default) { rows.collect { synchronized(seen) { seen += done(it) } } }
    withTimeout(5_000) { while (synchronized(seen) { seen.isEmpty() }) delay(20) }

    assertTrue(ToggleDone.toggle(todo, item.id))
    withTimeout(5_000) { while (synchronized(seen) { seen.last() } != true) delay(20) }
    assertTrue(ToggleDone.toggle(todo, item.id))
    withTimeout(5_000) { while (synchronized(seen) { seen.last() } != false) delay(20) }
    showing.cancel()

    assertFalse(todo.find(item.id)!!.done)
  }
}
