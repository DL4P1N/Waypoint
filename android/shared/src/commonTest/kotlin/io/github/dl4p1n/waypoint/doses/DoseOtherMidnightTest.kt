package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.notify.DoseCard
import io.github.dl4p1n.waypoint.notify.DoseNotifications
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneReminders
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * A phone travelling three hours behind the PC at home. The PC's midnight ends the dose's day while it's still 9 PM on
 * the phone, and a sync brings that here. The one database stands for both after that sync, read by two clocks: the
 * phone's ([now]) and the PC's, three hours ahead. All made up.
 */
class DoseOtherMidnightTest {
  /** Dec 16, 8:50 PM on the phone: before the PC's midnight, and before the made-up 10 PM dose. */
  private var now = LocalDateTime(2026, 12, 16, 20, 50)

  private fun at(day: Int, hour: Int, minute: Int) {
    now = LocalDateTime(2026, 12, day, hour, minute)
  }

  private val day = LocalDate(2026, 12, 16)
  private val night = ItemEntity(kind = "Reminder", title = "Made up vitamin", dueDate = "2026-12-16", dueTime = "22:00", recurrence = "Day/1/", dose = true)

  /** The PC's midnight, at 9 PM here, moves the dose on, and the phone has it by 9:10 PM. */
  private suspend fun World.pcMidnight() {
    at(16, 21, 0)
    pc.catchUp()
    at(16, 21, 10)
    doses.catchUp()
  }

  /** The dose cards set ahead on the phone, soonest first. */
  private suspend fun World.cards() = phone.planned(now).filter { DoseNotifications.cardOf(it.id) != null }

  private suspend fun World.history(id: Long) = db.history().forItem(id).map { it.dueDate to it.action }

  @Test
  fun a_day_the_pc_ended_early_is_still_asked_about_here() = world {
    val id = todo.add(night).id
    pcMidnight()
    // Everywhere the dose is on the 17th with the 16th gone by, and nothing moves it back.
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(id))
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })

    // The phone still asks at 10 PM, with a card for the 16th.
    assertEquals(listOf(Triple(id, day, LocalDateTime(2026, 12, 16, 22, 0))), doses.stillToAsk().map { Triple(it.item.id, it.day, it.at) })
    val card = cards().first()
    assertEquals(DoseNotifications.id(DoseCard(id, day, LocalDateTime(2026, 12, 16, 22, 0))), card.id)
    assertEquals(PhoneActions.DOSE, card.category)
    assertEquals(day.toString(), card.extras[PhoneActions.DAY])
    // The PC, where that day is over, asks nothing more.
    assertTrue(pc.stillToAsk().isEmpty())
  }

  @Test
  fun took_it_on_that_card_counts_for_its_day_and_leaves_one_line() = world {
    val id = todo.add(night).id
    pcMidnight()
    at(16, 22, 5)
    assertEquals("Made up vitamin: marked taken at 10:05 PM.", doses.answer(id, day, DoseAnswer.Took, followUp = false))
    assertEquals(listOf(day), doses.taken(id).map { it.dueOn })
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(id))
    // Tomorrow's is untouched, and the day is settled on both.
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertTrue(doses.stillToAsk().isEmpty())
    assertTrue(doses.cardSettled(id, day))
    assertTrue(pc.cardSettled(id, day))
    // Neither device's next look moves anything.
    assertTrue(pc.catchUp().moved.isEmpty())
    assertTrue(doses.catchUp().moved.isEmpty())
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(id))
  }

  @Test
  fun skip_on_that_card_settles_the_day_on_both() = world {
    val id = todo.add(night).id
    pcMidnight()
    assertFalse(doses.cardSettled(id, day))
    at(16, 22, 5)
    assertEquals("Skipped: Made up vitamin", doses.answer(id, day, DoseAnswer.Skip, followUp = false))
    // Still one Past, now written on the day itself, which is how a Skip reads everywhere.
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(id))
    assertEquals("2026-12-16T22:05:00", db.history().forItem(id).single().happenedAt)
    assertTrue(doses.cardSettled(id, day))
    assertTrue(pc.cardSettled(id, day))
    assertTrue(doses.stillToAsk().isEmpty())
    assertTrue(phone.planned(now).none { DoseNotifications.cardOf(it.id)?.day == day })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertTrue(doses.taken(id).isEmpty())
  }

  @Test
  fun not_now_on_that_card_comes_back_once_for_that_day() = world {
    val id = todo.add(night).id
    pcMidnight()
    at(16, 22, 0)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, day, DoseAnswer.NotNow, followUp = false))
    assertEquals(listOf("2026-12-16T22:10:00" to true, "2026-12-17T22:00:00" to false), db.reminders().forItem(id).map { it.remindAt to it.followUp })

    // A sync rewrites the reminders without the day they were for: the one coming back is still for the 16th.
    db.reminders().forItem(id).filter { it.followUp }.forEach { db.reminders().delete(it.id); db.reminders().insert(it.copy(id = 0, dueOn = null)) }
    at(16, 22, 1)
    val back = cards().first()
    assertEquals(DoseNotifications.id(DoseCard(id, day, LocalDateTime(2026, 12, 16, 22, 10))), back.id)
    assertEquals(PhoneActions.DOSE_ONCE, back.category)

    // It has no Not now, and pressing the first card's again adds nothing.
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, day, DoseAnswer.NotNow, followUp = false))
    assertEquals(2, db.reminders().forItem(id).size)

    at(16, 22, 11)
    assertEquals("Made up vitamin: marked taken at 10:11 PM.", doses.answer(id, day, DoseAnswer.Took, followUp = true))
    assertEquals(listOf(day), doses.taken(id).map { it.dueOn })
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(id))
  }

  @Test
  fun unanswered_this_phones_own_midnight_adds_nothing_and_a_late_took_it_still_counts() = world {
    val id = todo.add(night).id
    pcMidnight()
    at(17, 0, 2)
    assertTrue(doses.catchUp().moved.isEmpty())
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(id))
    // The day is over here too now, so nothing more is asked.
    assertTrue(doses.stillToAsk().isEmpty())

    at(17, 0, 30)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(day), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(id))
  }

  @Test
  fun answered_here_before_the_pcs_midnight_it_is_never_asked_again() = world {
    val taken = todo.add(night).id
    val skipped = todo.add(night.copy(title = "Made up drops")).id
    at(16, 20, 55)
    assertTrue(doses.take(taken)!!.recorded)
    assertEquals("Skipped: Made up drops", doses.answer(skipped, day, DoseAnswer.Skip, followUp = false))

    pcMidnight()
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(taken))
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(skipped))
    assertTrue(doses.stillToAsk().isEmpty())
    assertTrue(phone.planned(now).none { DoseNotifications.cardOf(it.id)?.day == day })
  }

  @Test
  fun took_it_on_to_do_is_for_today_while_today_isnt_over_here() = world {
    val id = todo.add(night).id
    // Last night's was marked late, just after midnight here.
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-15", takenAt = "2026-12-16T00:20:00"))
    pcMidnight()
    at(16, 21, 30)
    val reply = doses.take(id)!!
    assertTrue(reply.recorded)
    assertEquals("Made up vitamin: marked taken at 9:30 PM.", reply.text)
    assertEquals(listOf(day, LocalDate(2026, 12, 15)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(id))
    assertEquals("Already marked taken at 9:30 PM.", doses.take(id)!!.text)
  }

  @Test
  fun several_doses_each_keep_their_own_day() = world {
    val early = todo.add(night.copy(title = "Made up drops", dueTime = "20:00")).id
    val late = todo.add(night).id
    val asks = PendingDoseAsks(MemoryKeyValues())
    pcMidnight()
    // Both days went by on the PC. Only the 10 PM one is still ahead here; the 8 PM one already rang on this phone.
    asks.note(doses.stillToAsk(), now)
    assertEquals(LocalDateTime(2026, 12, 16, 22, 0), asks.nextAt())
    assertEquals(listOf(late), phone.planned(now).mapNotNull { DoseNotifications.cardOf(it.id) }.filter { it.day == day }.map { it.itemId })
    at(16, 22, 0)
    assertEquals(listOf(late), asks.take(doses.stillToAsk(), now).map { it.item.id })

    // Each answer is its own dose's.
    assertEquals("Made up vitamin: marked taken at 10:00 PM.", doses.answer(late, day, DoseAnswer.Took, followUp = false))
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), history(late))
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(early))
    assertTrue(doses.taken(early).isEmpty())
    assertTrue(doses.take(early)!!.recorded)
    assertEquals(listOf(day), doses.taken(early).map { it.dueOn })
    assertEquals(listOf("2026-12-17", "2026-12-17"), listOf(early, late).map { todo.find(it)!!.dueDate })
  }

  @Test
  fun undoing_the_took_it_puts_the_day_back() = world {
    val id = todo.add(night).id
    pcMidnight()
    at(16, 22, 5)
    doses.answer(id, day, DoseAnswer.Took, followUp = false)
    at(16, 22, 6)
    todo.reopen(id)
    assertTrue(doses.taken(id).isEmpty())
    assertEquals("2026-12-16", todo.find(id)!!.dueDate)
    // It's on its own day again with its reminder, so there's nothing to ask on the side.
    assertEquals(listOf("2026-12-16T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertTrue(doses.stillToAsk().isEmpty())
  }

  @Test
  fun once_the_clock_says_the_day_is_over_here_nothing_is_asked() = world {
    val id = todo.add(night).id
    val asks = PendingDoseAsks(MemoryKeyValues())
    pcMidnight()
    asks.note(doses.stillToAsk(), now)
    assertEquals(LocalDateTime(2026, 12, 16, 22, 0), asks.nextAt())
    // The phone's clock goes on to the PC's time zone before 10 PM came here.
    now = now.plusHours(3)
    assertTrue(doses.stillToAsk().isEmpty())
    asks.note(doses.stillToAsk(), now)
    assertNull(asks.nextAt())
    assertTrue(asks.take(doses.stillToAsk(), now).isEmpty())
    assertTrue(phone.planned(now).none { DoseNotifications.cardOf(it.id)?.day == day })
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(id))
  }

  @Test
  fun the_ask_rings_once_even_when_the_clock_goes_back_an_hour() = world {
    val id = todo.add(night).id
    val asks = PendingDoseAsks(MemoryKeyValues())
    pcMidnight()
    asks.note(doses.stillToAsk(), now)
    at(16, 22, 0)
    assertEquals(listOf(id), asks.take(doses.stillToAsk(), now).map { it.item.id })
    assertTrue(asks.take(doses.stillToAsk(), now).isEmpty())
    // An hour back, 10 PM comes a second time.
    at(16, 21, 30)
    asks.note(doses.stillToAsk(), now)
    assertNull(asks.nextAt())
    at(16, 22, 0)
    assertTrue(asks.take(doses.stillToAsk(), now).isEmpty())
  }

  @Test
  fun a_day_that_ended_elsewhere_after_its_time_here_isnt_asked_again() = world {
    val id = todo.add(night.copy(dueTime = "20:00")).id
    val asks = PendingDoseAsks(MemoryKeyValues())
    // 8 PM rang here on its own reminder, an hour before the PC's midnight.
    pcMidnight()
    assertEquals(listOf(id), doses.stillToAsk().map { it.item.id })
    asks.note(doses.stillToAsk(), now)
    assertNull(asks.nextAt())
    assertTrue(asks.take(doses.stillToAsk(), now).isEmpty())
    assertTrue(phone.planned(now).none { DoseNotifications.cardOf(it.id)?.day == day })
  }

  @Test
  fun a_day_that_went_by_at_this_phones_own_midnight_isnt_one() = world {
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.catchUp()
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), history(id))
    assertTrue(doses.stillToAsk().isEmpty())
    assertTrue(pc.stillToAsk().isEmpty())
  }

  private class World(val db: WaypointDatabase, val todo: TodoStore, val doses: DoseStore, val pc: DoseStore, val phone: PhoneReminders)

  private fun world(block: suspend World.() -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val todo = TodoStore(db) { now }
      val doses = DoseStore(db, { now }, todo)
      val pc = DoseStore(db, { now.plusHours(3) })
      runBlocking { World(db, todo, doses, pc, PhoneReminders(db, { now }, todo, doses)).block() }
    } finally {
      db.close()
    }
  }
}
