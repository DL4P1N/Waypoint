package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.notify.NotificationsOff
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reminders while notifications are off, and once they're back, with made-up items and the clock held still. */
class ReminderRoundTest {
  private var now = LocalDateTime.of(2026, 12, 8, 16, 0)
  private var allowed = true
  private val off = NotificationsOff(MemoryKeyValues())

  private fun reminder(id: Long, at: LocalDateTime, dose: Boolean = false) =
    FiredReminder(
      Item(id, ItemKind.Reminder, "Made-up errand $id", dueDate = at.toLocalDate(), recurrence = if (dose) Recurrence.parse("Day/1/") else null, dose = dose),
      StoredReminder(100 + id, id, at, message = null),
      at.toLocalDate(),
    )

  /** The reminders waiting in the database, and what became of them. */
  private inner class Work : ReminderWork {
    val waiting = ArrayList<FiredReminder>()
    val cards = ArrayList<Long>()
    val rang = ArrayList<Long>()
    val noted = ArrayList<List<Long>>()
    var checks = 0

    override suspend fun takeDue(): List<FiredReminder> = waiting.filter { it.reminder.at <= now }.also { waiting.removeAll(it) }

    override suspend fun moveOnMissed() {}

    override suspend fun shown(fired: FiredReminder) {
      cards += fired.item.id
    }

    override suspend fun deliver(fired: List<FiredReminder>, now: LocalDateTime) {
      if (allowed) rang += fired.map { it.item.id }
    }

    override suspend fun checkHandedOver(now: LocalDateTime) {
      checks++
    }

    override suspend fun note(missed: List<FiredReminder>) {
      noted += missed.map { it.item.id }
    }
  }

  private val work = Work()
  private val round = ReminderRound({ allowed }, off, { now }, work)

  @Test
  fun a_due_reminder_rings_as_always_while_notifications_are_on() = runTest {
    work.waiting += reminder(1, now)
    assertTrue(round.run())
    assertEquals(listOf(1L), work.rang)
    assertEquals(listOf(1L), work.cards)
    assertTrue(work.noted.isEmpty())
  }

  @Test
  fun a_reminder_that_cannot_show_is_kept_and_shown_once_notifications_are_back() = runTest {
    allowed = false
    work.waiting += reminder(1, now)
    assertFalse(round.run())
    assertEquals(1, work.waiting.size)
    assertTrue(work.cards.isEmpty())
    // Nor is one the PC took given up on.
    assertEquals(0, work.checks)

    now = now.plusMinutes(20)
    allowed = true
    assertTrue(round.run())
    assertEquals(listOf(1L), work.rang)
    assertTrue(work.waiting.isEmpty())
  }

  @Test
  fun a_long_time_off_comes_back_as_three_cards_at_most_and_one_note() = runTest {
    allowed = false
    round.run()
    val start = now
    (1L..10L).forEach { work.waiting += reminder(it, start.plusHours(it)) }
    now = start.plusHours(10)
    round.run()
    assertEquals(10, work.waiting.size)

    allowed = true
    now = start.plusHours(10).plusMinutes(1)
    round.run()
    // The last two hours' ring; the rest are only named, and don't count as cards left unanswered.
    assertEquals(listOf(9L, 10L), work.rang)
    assertEquals(listOf(9L, 10L), work.cards)
    assertEquals(listOf((1L..8L).toList()), work.noted)

    // The next one rings as always, and nothing is noted twice.
    work.waiting += reminder(11, now.plusMinutes(5))
    now = now.plusMinutes(5)
    round.run()
    assertEquals(listOf(9L, 10L, 11L), work.rang)
    assertEquals(1, work.noted.size)
  }

  @Test
  fun todays_dose_still_gets_its_card_hours_later() = runTest {
    allowed = false
    work.waiting += reminder(1, now.minusHours(8), dose = true)
    work.waiting += reminder(2, now.minusHours(8))
    round.run()
    allowed = true
    round.run()
    assertEquals(listOf(1L), work.rang)
    assertEquals(listOf(listOf(2L)), work.noted)
  }

  @Test
  fun a_phone_that_was_only_switched_off_still_rings_what_it_missed() = runTest {
    work.waiting += reminder(1, now.minusHours(9))
    round.run()
    assertEquals(listOf(1L), work.rang)
    assertTrue(work.noted.isEmpty())
  }

  @Test
  fun a_held_reminder_does_not_set_an_alarm_that_goes_off_at_once() {
    val held = now.minusMinutes(5)
    val later = now.plusHours(1)
    assertEquals(later, ReminderRound.nextWake(listOf(held, null, later), canShow = false, now))
    assertNull(ReminderRound.nextWake(listOf(held, now), canShow = false, now))
    assertEquals(held, ReminderRound.nextWake(listOf(held, later), canShow = true, now))
  }
}
