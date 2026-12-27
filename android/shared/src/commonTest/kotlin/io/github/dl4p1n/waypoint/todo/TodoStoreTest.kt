package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus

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
  fun aTypedLineIsReadForItsDayAndTime() = withStore { db, store ->
    val added = assertNotNull(store.add("Dentist Friday at 3pm"))
    assertEquals("Dentist", added.title)
    assertEquals(ItemKind.Reminder.name, added.kind)
    assertEquals("2026-12-11", added.dueDate)
    assertEquals("15:00", added.dueTime)
    // A Reminder gets one when it's due, as on Android.
    assertEquals(listOf("2026-12-11T15:00:00"), db.reminders().forItem(added.id).map { it.remindAt })
    val read = QuickCapture.parse("Dentist Friday at 3pm", now) as CaptureResult.Added
    assertEquals("Added Dentist to To do, for Fri, Dec 11 at 3:00 PM", read.capture.confirmation)

    val weekly = assertNotNull(store.add("water the plants every saturday"))
    assertEquals("Week/1/", weekly.recurrence)
    assertEquals("2026-12-12", weekly.dueDate)

    // A line that only gets a hint adds nothing.
    assertNull(store.add("call at 4:75"))
  }

  @Test
  fun aRepeatingItemRemindedEarlyMovesOnOnlyOnceItsDayIsOver() = withStore { db, store ->
    suspend fun event(title: String, date: String, early: Int? = 1440) =
      store.insert(ItemEntity(kind = ItemKind.Event.name, title = title, dueDate = date, dueTime = "10:00", recurrence = "Week/1/", remindBefore = early))
    val today = now.date
    val yesterday = today.minus(1, DateTimeUnit.DAY)
    val missed = event("Team meeting", yesterday.toString())
    val stays = event("Book club", today.toString())
    val plain = event("Choir", yesterday.toString(), early = null)
    val waiting = event("Swimming", yesterday.toString())
    db.reminders().insert(ReminderEntity(itemId = waiting, remindAt = "${today}T23:00:00", followUp = true))

    assertEquals(listOf(missed), store.moveOnMissed())

    val moved = store.find(missed)!!
    assertEquals(yesterday.plus(7, DateTimeUnit.DAY).toString(), moved.dueDate)
    assertEquals(listOf("${yesterday.plus(6, DateTimeUnit.DAY)}T10:00:00"), db.reminders().forItem(missed).map { it.remindAt })
    assertEquals(listOf(HistoryAction.PAST), db.history().forItem(missed).map { it.action })
    assertEquals(listOf(today.toString(), yesterday.toString(), yesterday.toString()), listOf(stays, plain, waiting).map { store.find(it)!!.dueDate })
    // The one on today is next, when today is over.
    assertEquals("${today.plus(1, DateTimeUnit.DAY)}T00:00", store.nextMissedAt().toString())
  }

  @Test
  fun aRepeatingItemMovesOnToItsNextDateAndUndoPutsItBack() = withStore { db, store ->
    val id =
      store.insert(ItemEntity(kind = ItemKind.Reminder.name, title = "Water the plants", dueDate = "2026-12-08", dueTime = "18:00", recurrence = "Week/1/"))
    db.reminders().insertAll(listOf(ReminderEntity(itemId = id, remindAt = "2026-12-08T18:00:00")))

    assertNotNull(store.finish(id))
    val moved = store.find(id)!!
    assertFalse(moved.done)
    assertEquals("2026-12-15", moved.dueDate)
    assertNull(moved.usualDate)
    assertEquals(listOf("2026-12-15T18:00:00"), db.reminders().forItem(id).map { it.remindAt })
    val done = db.history().forItem(id).single()
    assertEquals(HistoryAction.DONE, done.action)
    assertEquals("2026-12-08", done.dueDate)
    assertEquals("2026-12-15", done.nextDueDate)
    assertEquals("2026-12-08T18:00:00", done.reminders)

    assertNotNull(store.reopen(id))
    val back = store.find(id)!!
    assertFalse(back.done)
    assertEquals("2026-12-08", back.dueDate)
    assertEquals(listOf("2026-12-08T18:00:00"), db.reminders().forItem(id).map { it.remindAt })
    val log = db.history().forItem(id)
    assertEquals(listOf(HistoryAction.DONE, HistoryAction.REOPENED), log.map { it.action })
    assertEquals(log[0].id, log[1].undoesId)
  }

  @Test
  fun anOverdueRepeatCountsFromItsUsualDate() = withStore { _, store ->
    // Moved from Monday the 7th to Tuesday; the next one still counts from the 7th, so it's Monday the 14th.
    val id = store.insert(ItemEntity(kind = ItemKind.Task.name, title = "Take out the bins", dueDate = "2026-12-08", usualDate = "2026-12-07", recurrence = "Week/1/"))
    assertNotNull(store.finish(id))
    assertEquals("2026-12-14", store.find(id)!!.dueDate)
  }

  @Test
  fun theEditFormsSavePlansTheRemindersAfreshAndUndoPutsThemBack() = withStore { db, store ->
    val added = store.add(ItemEntity(kind = "Task", title = "Made-up errand", dueDate = "2026-12-10", dueTime = "15:00", remindBefore = 60))
    assertEquals(listOf("2026-12-10T14:00:00"), db.reminders().forItem(added.id).map { it.remindAt })
    // A Not now still waiting is kept, and one that was swiped away and would come back isn't.
    db.reminders().insert(ReminderEntity(itemId = added.id, remindAt = "2026-12-08T09:40:00", followUp = true))
    db.reminders().insert(ReminderEntity(itemId = added.id, remindAt = "2026-12-08T09:45:00", followUp = true, cameBack = true))

    val before = assertNotNull(store.snapshot(added.id))
    val saved = assertNotNull(store.update(before.item.copy(title = "Made-up chore", dueTime = "16:00")))
    assertEquals("2026-12-08T09:30:00", saved.editedAt)
    assertEquals(added.uid, saved.uid)
    assertEquals(listOf("2026-12-08T09:40:00", "2026-12-10T15:00:00"), db.reminders().forItem(added.id).map { it.remindAt })

    store.restore(before)
    assertEquals("Made-up errand", store.find(added.id)!!.title)
    assertEquals("15:00", store.find(added.id)!!.dueTime)
    assertEquals(listOf("2026-12-08T09:40:00", "2026-12-08T09:45:00", "2026-12-10T14:00:00"), db.reminders().forItem(added.id).map { it.remindAt })
    assertNull(store.update(before.item.copy(id = 999)))
  }

  @Test
  fun stopRemindersStopsTheStepsTooAndKeepReminding() = withStore { db, store ->
    val added = store.add(ItemEntity(kind = "Task", title = "Made-up errand", repeatMinutes = 30))
    val step = store.add(ItemEntity(kind = "Reminder", title = "Made-up step", dueDate = "2026-12-09", parentItemId = added.id))
    assertEquals(1, db.reminders().forItem(added.id).size)
    assertNull(assertNotNull(store.stopReminders(added.id)).repeatMinutes)
    assertTrue(db.reminders().forItem(added.id).isEmpty() && db.reminders().forItem(step.id).isEmpty())
  }

  @Test
  fun rescheduleMovesTheDayKeepsTheTimeAndMovesTheReminders() = withStore { db, store ->
    val item = store.add(ItemEntity(kind = "Reminder", title = "Made-up call", dueDate = "2026-12-08", dueTime = "18:00"))
    assertEquals(listOf("2026-12-08T18:00:00"), db.reminders().forItem(item.id).map { it.remindAt })

    val moved = assertNotNull(store.reschedule(item.id, now.date.plus(2, DateTimeUnit.DAY)))
    assertEquals("2026-12-10" to "18:00", moved.dueDate to moved.dueTime)
    assertEquals("2026-12-08T09:30:00", moved.editedAt)
    assertNull(moved.usualDate)
    assertEquals(listOf("2026-12-10T18:00:00"), db.reminders().forItem(item.id).map { it.remindAt })

    // With a time picked, an event keeps its length.
    val event = store.add(ItemEntity(kind = "Event", title = "Made-up recital", dueDate = "2026-12-08", dueTime = "14:00", endTime = "15:30"))
    val later = assertNotNull(store.reschedule(event.id, now.date.plus(1, DateTimeUnit.DAY), LocalTime(17, 0)))
    assertEquals(listOf("2026-12-09", "17:00", "18:30"), listOf(later.dueDate, later.dueTime, later.endTime))
    assertNull(store.reschedule(9_999, now.date))
  }

  @Test
  fun aRepeatingItemMovedOnceStillCountsFromItsUsualDay() = withStore { _, store ->
    val weekly = store.add(ItemEntity(kind = "Task", title = "Made-up bins", dueDate = "2026-12-08", recurrence = "Week/1/"))
    val moved = assertNotNull(store.reschedule(weekly.id, now.date.plus(1, DateTimeUnit.DAY), LocalTime(7, 0)))
    // It moves this time only, and never takes a new time here.
    assertEquals(listOf("2026-12-09", null, "2026-12-08"), listOf(moved.dueDate, moved.dueTime, moved.usualDate))
    // Moved again, the usual day stays the first one.
    assertEquals("2026-12-08", store.reschedule(weekly.id, now.date.plus(2, DateTimeUnit.DAY))!!.usualDate)
    // Done, it comes back a week after its usual day, not after the day it was moved to.
    assertNotNull(store.finish(weekly.id))
    assertEquals("2026-12-15", store.find(weekly.id)!!.dueDate)
  }

  @Test
  fun onlyARepeatingItemStaysADose() = withStore { _, store ->
    val dose = store.add(ItemEntity(kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-09", recurrence = "Day/1/", dose = true))
    // A dose comes back once after Not now, so it never keeps reminding.
    assertNull(store.update(dose.copy(repeatMinutes = 30))!!.repeatMinutes)
    assertFalse(store.update(dose.copy(recurrence = null))!!.dose)
  }

  @Test
  fun aRenameSavedTwiceStillUndoesToTheOldName() = withStore { db, store ->
    val item = assertNotNull(store.add("Made-up old name"))
    val job = SupervisorJob()
    try {
      val model = TodoModel(store, DoseStore(db, { now }, store), CoroutineScope(Dispatchers.Default + job)) { now.date }
      // Each is let finish, so the second save finds the new name already there.
      suspend fun settled(act: () -> Unit) {
        val before = job.children.toSet()
        act()
        (job.children.toSet() - before).joinAll()
      }
      settled { model.rename(item, "Made-up new name") }
      assertEquals("Made-up new name", store.find(item.id)!!.title)
      settled { model.rename(item, "Made-up new name ") }
      settled { model.undo() }
      assertEquals("Made-up old name", store.find(item.id)!!.title)
    } finally {
      job.cancelAndJoin()
    }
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
