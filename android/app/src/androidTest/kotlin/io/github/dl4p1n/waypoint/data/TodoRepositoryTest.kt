package io.github.dl4p1n.waypoint.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The repository against a real Room database in memory, with a clock the test moves by hand. */
@RunWith(AndroidJUnit4::class)
class TodoRepositoryTest {
  private val today = LocalDate.of(2026, 11, 2)
  private var now: LocalDateTime = today.atTime(10, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo = TodoRepository(db, Now { now })
  }

  @After fun close() = db.close()

  private suspend fun history(id: Long) = db.history().forItem(id)

  @Test
  fun done_closes_a_plain_item_and_writes_history() = runTest {
    val item = repo.add(Item(0, ItemKind.Task, "Made up errand", today))

    repo.finish(item.id)

    val done = repo.find(item.id)!!
    assertTrue(done.done)
    assertEquals(now, done.doneAt)
    assertEquals(listOf(HistoryAction.DONE), history(item.id).map { it.action })
  }

  @Test
  fun done_moves_a_repeating_item_on_and_history_records_the_next_date() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up stretch", today, LocalTime.of(15, 0), recurrence = Recurrence(RecurrenceUnit.Day)))

    repo.finish(item.id)

    val moved = repo.find(item.id)!!
    assertFalse(moved.done)
    assertEquals(today.plusDays(1), moved.dueDate)
    assertEquals(listOf(today.plusDays(1).atTime(15, 0)), repo.remindersFor(item.id).map { it.at })
    val entry = history(item.id).single()
    assertEquals(HistoryAction.DONE, entry.action)
    assertEquals(today.toString(), entry.dueDate)
    assertEquals(today.plusDays(1).toString(), entry.nextDueDate)
  }

  @Test
  fun undo_of_done_on_a_repeating_item_puts_back_its_date_and_reminders() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up stretch", today, LocalTime.of(15, 0), recurrence = Recurrence(RecurrenceUnit.Week)))

    repo.finish(item.id)
    assertTrue(repo.reopen(item.id))

    val back = repo.find(item.id)!!
    assertEquals(today, back.dueDate)
    assertEquals(listOf(today.atTime(15, 0)), repo.remindersFor(item.id).map { it.at })
    assertEquals(listOf(HistoryAction.DONE, HistoryAction.REOPENED), history(item.id).map { it.action })
  }

  @Test
  fun reopen_brings_a_done_item_back() = runTest {
    val item = repo.add(Item(0, ItemKind.Task, "Made up errand", today))
    repo.finish(item.id)

    assertTrue(repo.reopen(item.id))

    val back = repo.find(item.id)!!
    assertFalse(back.done)
    assertNull(back.doneAt)
  }

  @Test
  fun delete_cancels_an_open_item_and_undo_restores_it_with_its_history() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today.plusDays(1), LocalTime.of(9, 0)))

    val deleted = repo.delete(item.id)!!

    assertTrue(repo.find(item.id)!!.canceled)
    assertTrue(repo.observeList().first().none { it.id == item.id })
    assertNull(repo.nextReminderAt())
    assertTrue(history(item.id).all { it.hidden })

    repo.undoDelete(deleted)

    val back = repo.find(item.id)!!
    assertFalse(back.canceled)
    assertFalse(back.done)
    assertEquals(today.plusDays(1).atTime(9, 0), repo.nextReminderAt())
    assertTrue(history(item.id).filter { it.action == HistoryAction.CANCELED }.none { it.hidden })
  }

  @Test
  fun delete_takes_a_done_item_off_the_list_and_undo_puts_it_back_done() = runTest {
    val item = repo.add(Item(0, ItemKind.Task, "Made up errand", today))
    repo.finish(item.id)

    val deleted = repo.delete(item.id)!!
    assertTrue(repo.observeList().first().none { it.id == item.id })

    repo.undoDelete(deleted)
    val back = repo.find(item.id)!!
    assertTrue(back.done)
    assertFalse(back.canceled)
  }

  @Test
  fun reschedule_moves_the_reminder_with_the_item_and_undo_puts_both_back() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(15, 0)))
    val before = repo.snapshot(item.id)!!

    repo.reschedule(item.id, today.plusDays(2))
    assertEquals(today.plusDays(2).atTime(15, 0), repo.nextReminderAt())

    repo.restore(before)
    assertEquals(today, repo.find(item.id)!!.dueDate)
    assertEquals(today.atTime(15, 0), repo.nextReminderAt())
  }

  @Test
  fun a_moved_repeating_item_still_counts_on_from_its_usual_date() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up bins", today, recurrence = Recurrence(RecurrenceUnit.Week)))

    repo.reschedule(item.id, today.plusDays(2))
    now = today.plusDays(2).atTime(10, 0)
    repo.finish(item.id)

    assertEquals(today.plusDays(7), repo.find(item.id)!!.dueDate)
  }

  @Test
  fun stop_reminders_stops_them_all() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(15, 0), repeatMinutes = 30))

    repo.stopReminders(item.id)

    assertTrue(repo.remindersFor(item.id).isEmpty())
    assertNull(repo.find(item.id)!!.repeatMinutes)
  }

  @Test
  fun a_fired_reminder_that_keeps_reminding_comes_back_after_half_an_hour() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up pills", today, LocalTime.of(10, 0), repeatMinutes = 30))

    val fired = repo.fireDue()

    assertEquals(listOf(item.id), fired.map { it.item.id })
    assertEquals(now.plusMinutes(30), repo.nextReminderAt())
  }

  @Test
  fun a_plain_fired_reminder_is_done_with_and_the_item_stays_open() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(9, 0)))

    assertEquals(1, repo.fireDue().size)

    assertNull(repo.nextReminderAt())
    assertFalse(repo.find(item.id)!!.done)
    assertTrue(repo.fireDue().isEmpty())
  }

  @Test
  fun a_missed_repeating_reminder_moves_the_item_on_as_past_and_done_on_its_card_keeps_it_as_done() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up stretch", today, LocalTime.of(9, 0), recurrence = Recurrence(RecurrenceUnit.Day)))

    val fired = repo.fireDue().single()
    assertEquals(today, fired.dueOn)
    assertEquals(today.plusDays(1), repo.find(item.id)!!.dueDate)
    assertEquals(HistoryAction.PAST, history(item.id).single().action)

    val reply = repo.doneFromNotification(item.id, fired.dueOn)

    assertEquals("Done for this time. It comes back on its next date.", reply)
    assertEquals(today.plusDays(1), repo.find(item.id)!!.dueDate)
    assertEquals(HistoryAction.DONE, history(item.id).single().action)
  }

  @Test
  fun done_on_a_card_finishes_a_plain_item() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(9, 0)))
    val fired = repo.fireDue().single()

    assertEquals("Done: Made up call", repo.doneFromNotification(item.id, fired.dueOn))
    assertTrue(repo.find(item.id)!!.done)
    assertNull(repo.doneFromNotification(item.id, fired.dueOn))
  }

  @Test
  fun not_now_brings_it_back_once_in_ten_minutes() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(9, 0)))
    val fired = repo.fireDue().single()

    assertEquals("Back in 10 minutes: Made up call", repo.notNow(item.id, fired.reminder.id))

    assertEquals(now.plusMinutes(10), repo.nextReminderAt())
    now = now.plusMinutes(10)
    val again = repo.fireDue().single()
    assertTrue(again.reminder.followUp)
    assertNull(repo.nextReminderAt())
  }

  @Test
  fun not_now_moving_a_plain_reminder_marks_it_as_the_one_follow_up() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today.plusDays(1), LocalTime.of(9, 0)))
    val row = repo.remindersFor(item.id).single()

    repo.notNow(item.id, row.id)

    val moved = repo.remindersFor(item.id).single()
    assertEquals(now.plusMinutes(10), moved.at)
    assertTrue("The card it brings back has no Not now", moved.followUp)
  }

  @Test
  fun not_now_on_one_that_keeps_reminding_waits_its_repeat() = runTest {
    now = today.atTime(9, 50)
    val item = repo.add(Item(0, ItemKind.Task, "Made up form", today, LocalTime.of(10, 0), repeatMinutes = 30, remindBeforeMinutes = 0))
    now = today.atTime(10, 0)
    val fired = repo.fireDue().single()

    assertEquals("Back in 30 minutes: Made up form", repo.notNow(item.id, fired.reminder.id))
    assertEquals(listOf(now.plusMinutes(30)), repo.remindersFor(item.id).map { it.at })
  }

  @Test
  fun a_not_now_follow_up_on_a_repeating_item_does_not_move_it_again() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up stretch", today, LocalTime.of(9, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    val fired = repo.fireDue().single()
    repo.notNow(item.id, fired.reminder.id)

    now = now.plusMinutes(10)
    repo.fireDue()

    assertEquals(today.plusDays(1), repo.find(item.id)!!.dueDate)
    assertEquals(listOf(today.plusDays(1).atTime(9, 0)), repo.remindersFor(item.id).map { it.at })
  }

  @Test
  fun done_on_the_card_not_now_brought_back_keeps_tomorrows() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up stretch", today, LocalTime.of(9, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    // The 9 AM card goes out and the item moves on to tomorrow. Not now on it, for today, brings it back at 9:10.
    val first = repo.fireDue().single()
    repo.notNow(item.id, first.reminder.id, first.dueOn)

    now = now.plusMinutes(10)
    val back = repo.fireDue().single()
    assertEquals(today, back.dueOn)
    repo.doneFromNotification(item.id, back.dueOn)

    // Done was for today's: tomorrow's is still waiting, with its reminder, and today's is Done in History.
    assertEquals(today.plusDays(1), repo.find(item.id)!!.dueDate)
    assertEquals(listOf(today.plusDays(1).atTime(9, 0)), repo.remindersFor(item.id).map { it.at })
    assertEquals(HistoryAction.DONE, history(item.id).single().action)
  }

  @Test
  fun two_missed_reminders_for_one_item_make_one_notification() = runTest {
    now = today.atTime(9, 0)
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, LocalTime.of(9, 30), remindBeforeMinutes = 15))
    assertEquals(2, repo.remindersFor(item.id).size)

    now = today.atTime(12, 0)
    val fired = repo.fireDue()

    assertEquals(1, fired.size)
    assertNotNull(fired.single().reminder)
  }
}
