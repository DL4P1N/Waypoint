package io.github.dl4p1n.waypoint.history

import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.HistoryEntity
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import kotlin.test.assertNull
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

  @Test
  fun a_doses_took_it_from_android_goes_back_as_it_was() = withStore { db, todo, history ->
    // Android's Took it on a daily dose: the dose moved on to tomorrow, History kept today's date and reminder, and
    // the day was recorded as taken. Made-up dose.
    val dose = todo.insert(ItemEntity(kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-09", dueTime = "08:00", recurrence = "Day/1/", dose = true))
    db.reminders().insert(ReminderEntity(itemId = dose, remindAt = "2026-12-09T08:00:00", message = "Made-up vitamin"))
    db.history()
      .insert(
        HistoryEntity(
          happenedAt = "2026-12-08T08:05:00", action = HistoryAction.DONE, itemId = dose, kind = "Reminder", title = "Made-up vitamin",
          dueDate = "2026-12-08", nextDueDate = "2026-12-09", reminders = "2026-12-08T08:00:00\tMade-up vitamin",
        )
      )
    db.doses().insert(DoseTakenEntity(itemId = dose, dueOn = "2026-12-08", takenAt = "2026-12-08T08:05:00"))
    val row = history.observe(HistoryFilter.All).first().single()
    assertTrue(row.canReopen)

    assertTrue(history.reopen(row))
    val back = todo.find(dose)!!
    assertEquals("2026-12-08", back.dueDate)
    assertFalse(back.done)
    assertNull(db.doses().on(dose, "2026-12-08"))
    assertEquals(listOf("2026-12-08T08:00:00"), db.reminders().forItem(dose).map { it.remindAt })
    assertEquals(listOf(HistoryAction.REOPENED), history.observe(HistoryFilter.Reopened).first().map { it.action })
  }

  @Test
  fun two_days_that_came_by_sync_undo_the_later_day_whatever_order_they_were_written_in() = withStore { db, todo, history ->
    // Sync writes rows in uid order, so Tuesday's close has the smaller id here though Monday's happened first.
    val (dose, monday, tuesday) = pillWithBothDaysClosed(db, todo, mondayAt = "2026-12-07T08:05:00", tuesdayAt = "2026-12-08T08:10:00")
    assertTrue(tuesday < monday)

    val rows = history.observe(HistoryFilter.All).first()
    assertEquals(listOf(tuesday), rows.filter { it.canReopen }.map { it.id })
    assertEquals(tuesday, db.history().latestClose(dose)!!.id)

    assertTrue(history.reopen(rows.single { it.id == tuesday }))
    assertEquals("2026-12-08", todo.find(dose)!!.dueDate)
    // Only Tuesday's taken mark is forgotten.
    assertNotNull(db.doses().on(dose, "2026-12-07"))
    assertNull(db.doses().on(dose, "2026-12-08"))
  }

  @Test
  fun days_closed_at_one_moment_or_marked_taken_late_still_undo_the_later_day() {
    // Catching up closes both days at one time. A late Took it gives Monday's close the newest time.
    for ((mondayAt, tuesdayAt) in listOf("2026-12-09T00:00:00" to "2026-12-09T00:00:00", "2026-12-09T07:30:00" to "2026-12-09T00:00:00")) {
      withStore { db, todo, history ->
        val (dose, _, tuesday) = pillWithBothDaysClosed(db, todo, mondayAt, tuesdayAt)
        assertEquals(listOf(tuesday), history.observe(HistoryFilter.All).first().filter { it.canReopen }.map { it.id })
        assertEquals(tuesday, db.history().latestClose(dose)!!.id)
      }
    }
  }

  @Test
  fun a_took_it_undone_after_not_a_dose_still_forgets_that_days_mark() = withStore { db, todo, history ->
    val dose = todo.insert(ItemEntity(kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-09", dueTime = "08:00", recurrence = "Day/1/", dose = true))
    db.history().insert(HistoryEntity(happenedAt = "2026-12-08T08:05:00", action = HistoryAction.DONE, itemId = dose, kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-08", nextDueDate = "2026-12-09"))
    db.doses().insert(DoseTakenEntity(itemId = dose, dueOn = "2026-12-08", takenAt = "2026-12-08T08:05:00"))
    // Not a dose, from its menu.
    db.items().update(todo.find(dose)!!.copy(dose = false))

    assertTrue(history.reopen(history.observe(HistoryFilter.All).first().single()))
    assertEquals("2026-12-08", todo.find(dose)!!.dueDate)
    assertNull(db.doses().on(dose, "2026-12-08"))
  }

  @Test
  fun a_row_thats_no_longer_the_latest_close_isnt_undone_and_no_other_day_is() = withStore { db, todo, history ->
    // Monday's menu was opened while Monday was the latest close. Tuesday's then came by sync.
    val (dose, monday, _) = pillWithBothDaysClosed(db, todo, mondayAt = "2026-12-07T08:05:00", tuesdayAt = "2026-12-08T08:10:00")
    val stale = history.observe(HistoryFilter.All).first().single { it.id == monday }.copy(canReopen = true)

    assertFalse(history.reopen(stale))
    assertEquals("2026-12-09", todo.find(dose)!!.dueDate)
    assertNotNull(db.doses().on(dose, "2026-12-07"))
    assertNotNull(db.doses().on(dose, "2026-12-08"))
    assertTrue(history.observe(HistoryFilter.Reopened).first().isEmpty())
  }

  @Test
  fun a_last_done_with_no_date_is_the_one_undo_takes_back_not_an_older_day() = withStore { db, todo, history ->
    // Monday's was finished and it moved on. Then Repeat, None and No date, and it was finished for good.
    val task = todo.insert(ItemEntity(kind = "Task", title = "Made-up stretch", done = true, doneAt = "2026-12-08T09:00:00"))
    val monday = db.history().insert(HistoryEntity(happenedAt = "2026-12-07T08:05:00", action = HistoryAction.DONE, itemId = task, kind = "Task", title = "Made-up stretch", dueDate = "2026-12-07", nextDueDate = "2026-12-08"))
    val last = db.history().insert(HistoryEntity(happenedAt = "2026-12-08T09:00:00", action = HistoryAction.DONE, itemId = task, kind = "Task", title = "Made-up stretch"))

    val rows = history.observe(HistoryFilter.All).first()
    assertEquals(listOf(last), rows.filter { it.canReopen }.map { it.id })
    assertEquals(last, db.history().latestClose(task)!!.id)
    assertFalse(history.reopen(rows.single { it.id == monday }.copy(canReopen = true)))

    assertTrue(history.reopen(rows.single { it.id == last }))
    val back = todo.find(task)!!
    assertFalse(back.done)
    assertNull(back.dueDate)
  }

  @Test
  fun a_close_with_no_next_date_only_leads_while_the_item_is_finished() = withStore { db, todo, _ ->
    // A row from before next dates were kept has none either. The item is open, so the day still decides.
    val task = todo.insert(ItemEntity(kind = "Reminder", title = "Made-up stretch", dueDate = "2026-12-09", recurrence = "Day/1/"))
    db.history().insert(HistoryEntity(happenedAt = "2026-12-08T09:00:00", action = HistoryAction.DONE, itemId = task, kind = "Reminder", title = "Made-up stretch", dueDate = "2026-12-07"))
    val tuesday = db.history().insert(HistoryEntity(happenedAt = "2026-12-08T08:00:00", action = HistoryAction.DONE, itemId = task, kind = "Reminder", title = "Made-up stretch", dueDate = "2026-12-08", nextDueDate = "2026-12-09"))
    assertEquals(tuesday, db.history().latestClose(task)!!.id)
  }

  @Test
  fun the_days_past_is_the_one_that_stands_not_one_since_undone() = withStore { db, todo, _ ->
    val dose = todo.insert(ItemEntity(kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-09", dueTime = "08:00", recurrence = "Day/1/", dose = true))
    fun past(at: String) = HistoryEntity(happenedAt = at, action = HistoryAction.PAST, itemId = dose, kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-08", nextDueDate = "2026-12-09")
    val standing = db.history().insert(past("2026-12-09T00:00:00"))
    // An earlier Past for the same day that was undone on another device, written later by sync.
    val undone = db.history().insert(past("2026-12-08T23:00:00"))
    db.history().insert(HistoryEntity(happenedAt = "2026-12-08T23:05:00", action = HistoryAction.REOPENED, itemId = dose, kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-08", undoesId = undone))
    assertEquals(standing, db.history().latestPast(dose, "2026-12-08")!!.id)
  }

  /** A made-up daily dose now due Wednesday, with Tuesday's close written before Monday's. Gives the dose, Monday's row and Tuesday's. */
  private suspend fun pillWithBothDaysClosed(db: WaypointDatabase, todo: TodoStore, mondayAt: String, tuesdayAt: String): Triple<Long, Long, Long> {
    val dose = todo.insert(ItemEntity(kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-09", dueTime = "08:00", recurrence = "Day/1/", dose = true))
    fun close(uid: String, at: String, due: String, next: String) =
      HistoryEntity(happenedAt = at, action = HistoryAction.DONE, itemId = dose, kind = "Reminder", title = "Made-up pill", dueDate = due, nextDueDate = next, uid = uid)
    val tuesday = db.history().insert(close("1f000000-0000-4000-8000-0000000000b2", tuesdayAt, "2026-12-08", "2026-12-09"))
    val monday = db.history().insert(close("f1000000-0000-4000-8000-0000000000a1", mondayAt, "2026-12-07", "2026-12-08"))
    db.doses().insert(DoseTakenEntity(itemId = dose, dueOn = "2026-12-07", takenAt = "2026-12-07T08:05:00"))
    db.doses().insert(DoseTakenEntity(itemId = dose, dueOn = "2026-12-08", takenAt = "2026-12-08T08:10:00"))
    return Triple(dose, monday, tuesday)
  }

  @Test
  fun the_view_is_kept_under_androids_key() {
    val prefs = MemoryKeyValues()
    assertEquals(HistoryFilter.All, HistoryView.read(prefs))
    HistoryView.save(prefs, HistoryFilter.Canceled)
    assertEquals("Canceled", prefs.getString("history_view"))
    assertEquals(HistoryFilter.Canceled, HistoryView.read(prefs))
    prefs.putString("history_view", "Something newer")
    assertEquals(HistoryFilter.All, HistoryView.read(prefs))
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
