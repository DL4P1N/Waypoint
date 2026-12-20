package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Took it, Not now and Skip on the shared database, with a clock the test moves by hand. All made up. */
class DoseStoreTest {
  /** Dec 16, 9 PM: an hour before the made-up 10 PM dose. */
  private var now = LocalDateTime(2026, 12, 16, 21, 0)

  private fun at(day: Int, hour: Int, minute: Int) {
    now = LocalDateTime(2026, 12, day, hour, minute)
  }

  private val night = ItemEntity(kind = "Reminder", title = "Made up vitamin", dueDate = "2026-12-16", dueTime = "22:00", recurrence = "Day/1/", dose = true)

  @Test
  fun took_it_just_after_midnight_counts_for_last_night_and_keeps_tonights() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    // Last night's 10 PM went by untaken, and midnight moved it on to tonight's.
    at(17, 0, 2)
    assertTrue(doses.moveOnPast())
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    at(17, 0, 40)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    // Tonight's is still to come, and last night's now reads Done in History.
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun a_second_took_it_just_after_midnight_changes_nothing() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.moveOnPast()
    at(17, 0, 40)
    doses.take(id)

    at(17, 0, 41)
    assertEquals(DoseReply("Already marked taken at 12:40 AM.", recorded = false), doses.take(id))
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(1, db.history().forItem(id).size)

    // Tonight's own Took it, once its time has come, still counts.
    at(17, 22, 5)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
  }

  @Test
  fun took_it_after_midnight_once_last_nights_was_taken_on_time_changes_nothing() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(16, 22, 3)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    at(17, 0, 30)
    assertEquals(DoseReply("Already marked taken yesterday at 10:03 PM.", recorded = false), doses.take(id))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
  }

  @Test
  fun with_nothing_known_about_last_night_took_it_is_todays() = withDoses { _, todo, doses ->
    // Started today, so there was no dose last night.
    at(17, 0, 10)
    val id = todo.add(night.copy(dueDate = "2026-12-17")).id
    at(17, 0, 40)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 17)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
  }

  @Test
  fun a_card_still_answers_for_its_own_day_in_the_late_window() = withDoses { _, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.moveOnPast()
    at(17, 0, 40)
    doses.take(id)
    // Today's own card names its day, so it's for that one.
    doses.answer(id, LocalDate(2026, 12, 17), DoseAnswer.Took, followUp = false)
    assertEquals(setOf(LocalDate(2026, 12, 16), LocalDate(2026, 12, 17)), doses.taken(id).map { it.dueOn }.toSet())
  }

  @Test
  fun took_it_in_the_afternoon_is_todays_and_only_once() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.moveOnPast()
    at(17, 15, 0)
    assertEquals("Made up vitamin: marked taken at 3:00 PM.", doses.take(id)!!.text)
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    at(17, 16, 0)
    assertEquals("Already marked taken at 3:00 PM.", doses.take(id)!!.text)
    assertEquals(1, doses.taken(id).size)

    // Put back from History: the day's Took it goes too.
    assertNotNull(todo.reopen(id))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertTrue(db.doses().forItem(id).isEmpty())
  }

  @Test
  fun not_now_comes_back_once_and_skip_lets_the_day_go() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    val day = LocalDate(2026, 12, 16)
    at(16, 22, 0)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, day, DoseAnswer.NotNow, followUp = false))
    val back = db.reminders().forItem(id).single { it.followUp }
    assertEquals("2026-12-16T22:10:00" to "2026-12-16", back.remindAt to back.dueOn)

    assertEquals("Skipped: Made up vitamin", doses.answer(id, day, DoseAnswer.Skip, followUp = true))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf(HistoryAction.PAST), db.history().forItem(id).map { it.action })
    assertTrue(doses.taken(id).isEmpty())
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, day, DoseAnswer.Skip, followUp = true))
    assertEquals("That reminder is gone.", doses.answer(999, day, DoseAnswer.Took, followUp = false))
  }

  @Test
  fun catching_up_keeps_each_day_that_went_by() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(19, 9, 0)
    doses.catchUp()
    assertEquals("2026-12-19", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16", "2026-12-17", "2026-12-18"), db.history().forItem(id).map { it.dueDate })
    assertEquals(listOf("2026-12-19T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    // Looking again changes nothing.
    doses.catchUp()
    assertEquals(3, db.history().forItem(id).size)

    // A weekly one steps by its own weeks, and one far back goes straight to now.
    val weekly = todo.add(night.copy(title = "Made up weekly", dueDate = "2026-12-04", recurrence = "Week/1/")).id
    val old = todo.add(night.copy(title = "Made up old one", dueDate = "2026-01-01")).id
    doses.catchUp()
    assertEquals("2026-12-25", todo.find(weekly)!!.dueDate)
    assertEquals("2026-12-19", todo.find(old)!!.dueDate)
  }

  @Test
  fun a_day_another_device_marked_taken_is_not_asked_about_again() = withDoses { db, todo, doses ->
    // The PC marked the 17th taken; this phone, asleep since, then put the dose on the 17th and a sync kept that.
    at(17, 9, 0)
    val id = todo.add(night.copy(dueDate = "2026-12-17", dueTime = "08:00")).id
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-17", takenAt = "2026-12-17T08:05:00"))
    doses.catchUp()
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertTrue(db.history().forItem(id).isEmpty())

    // Moved back by hand since it was taken, it stays where it was put.
    todo.update(todo.find(id)!!.copy(dueDate = "2026-12-17", dueTime = "21:00"))
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
  }

  @Test
  fun only_a_repeating_item_becomes_a_dose_and_questions_are_answered() = withDoses { _, todo, doses ->
    val plain = todo.add("Made up errand")!!
    assertEquals(Doses.ONLY_REPEATING, doses.setDose(plain.id, true))
    assertEquals(Doses.NONE_YET, doses.reply("did I take my meds?"))
    val id = todo.add(night.copy(dose = false, repeatMinutes = 30)).id
    assertNull(doses.take(id))
    assertEquals("Made up vitamin is now a dose. Its reminder says Took it.", doses.setDose(id, true))
    assertNull(todo.find(id)!!.repeatMinutes)
    assertEquals(LocalDateTime(2026, 12, 17, 0, 0), doses.nextMoveOnAt())
    at(16, 22, 4)
    doses.take(id)
    assertEquals("Yes, at 10:04 PM today.", doses.reply("did I take my vitamin?"))
    assertNull(doses.reply("did I take out the trash?"))
    assertEquals("Made up vitamin is a plain reminder again.", doses.setDose(id, false))
    assertFalse(todo.find(id)!!.dose)
  }

  private fun withDoses(block: suspend (WaypointDatabase, TodoStore, DoseStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val todo = TodoStore(db) { now }
      runBlocking { block(db, todo, DoseStore(db, { now }, todo)) }
    } finally {
      db.close()
    }
  }
}
