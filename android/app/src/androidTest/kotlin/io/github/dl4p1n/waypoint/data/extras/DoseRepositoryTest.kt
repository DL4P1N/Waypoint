package io.github.dl4p1n.waypoint.data.extras

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.doses.DoseAnswer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.toKotlinLocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Took it on a dose, against a real Room database in memory, with a clock the test moves by hand. All made up. */
@RunWith(AndroidJUnit4::class)
class DoseRepositoryTest {
  private val today = LocalDate.of(2026, 12, 17)
  private var now: LocalDateTime = today.minusDays(1).atTime(21, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var doses: DoseRepository
  private lateinit var todo: TodoRepository

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(ApplicationProvider.getApplicationContext())
    todo = TodoRepository(db, Now { now })
    doses = DoseRepository(db, Now { now })
  }

  @After fun close() = db.close()

  @Test
  fun took_it_just_after_midnight_counts_for_last_night_and_keeps_tonights() = runTest {
    val item = todo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today.minusDays(1), LocalTime.of(22, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    doses.setDose(item.id, true)

    // Last night's 10 PM went by untaken, and midnight moved it on to tonight's.
    now = today.atTime(0, 2)
    assertTrue(doses.catchUp())
    assertEquals(today, todo.find(item.id)!!.dueDate)

    now = today.atTime(0, 40)
    val reply = doses.take(item.id)!!

    assertTrue(reply.recorded)
    assertEquals(listOf(today.minusDays(1).toKotlinLocalDate()), doses.taken(item.id).map { it.dueOn })
    // Tonight's is still to come, and last night's now reads Done in History.
    assertEquals(today, todo.find(item.id)!!.dueDate)
    assertEquals(HistoryAction.DONE, db.history().forItem(item.id).last { it.dueDate == today.minusDays(1).toString() }.action)
  }

  @Test
  fun a_second_took_it_just_after_midnight_leaves_tonights_alone() = runTest {
    val item = todo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today.minusDays(1), LocalTime.of(22, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    doses.setDose(item.id, true)
    now = today.atTime(0, 2)
    doses.catchUp()

    now = today.atTime(0, 40)
    assertTrue(doses.take(item.id)!!.recorded)
    now = today.atTime(0, 41)
    val again = doses.take(item.id)!!

    assertFalse(again.recorded)
    assertEquals("Already marked taken at 12:40 AM, for yesterday's dose.", again.text)
    assertEquals(today, todo.find(item.id)!!.dueDate)
    assertEquals(listOf(today.atTime(22, 0)), todo.remindersFor(item.id).map { it.at })
  }

  @Test
  fun took_it_in_the_afternoon_is_todays() = runTest {
    val item = todo.add(Item(0, ItemKind.Reminder, "Made up vitamin", today.minusDays(1), LocalTime.of(22, 0), recurrence = Recurrence(RecurrenceUnit.Day)))
    doses.setDose(item.id, true)
    now = today.atTime(0, 2)
    doses.catchUp()

    now = today.atTime(15, 0)
    doses.take(item.id)

    assertEquals(listOf(today.toKotlinLocalDate()), doses.taken(item.id).map { it.dueOn })
    assertEquals(today.plusDays(1), todo.find(item.id)!!.dueDate)
  }
  @Test
  fun not_now_just_before_midnight_comes_back_for_that_night_and_took_it_leaves_tonights() = runTest {
    val yesterday = today.minusDays(1)
    val item = todo.add(Item(0, ItemKind.Reminder, "Made up vitamin", yesterday, LocalTime.of(23, 50), recurrence = Recurrence(RecurrenceUnit.Day)))
    doses.setDose(item.id, true)
    now = yesterday.atTime(23, 50)
    todo.fireDue()
    now = yesterday.atTime(23, 53)
    doses.answer(item.id, yesterday, DoseAnswer.NotNow, followUp = false)

    // The midnight alarm moves the dose on to tonight, and the Not now still comes back, for last night.
    now = today.atTime(0, 0)
    assertTrue(doses.catchUp())
    assertEquals(today, todo.find(item.id)!!.dueDate)
    now = today.atTime(0, 3)
    val back = todo.fireDue().single()
    assertTrue(back.reminder.followUp)
    assertEquals(yesterday, back.dueOn)

    now = today.atTime(0, 4)
    doses.answer(item.id, back.dueOn!!, DoseAnswer.Took, followUp = true)
    assertEquals(listOf(yesterday.toKotlinLocalDate()), doses.taken(item.id).map { it.dueOn })
    assertEquals(today, todo.find(item.id)!!.dueDate)
    assertEquals(listOf(today.atTime(23, 50)), todo.remindersFor(item.id).map { it.at })
  }
}
