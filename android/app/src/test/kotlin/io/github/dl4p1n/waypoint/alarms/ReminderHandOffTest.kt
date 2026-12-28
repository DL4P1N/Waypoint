package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.Answer
import io.github.dl4p1n.waypoint.sync.engine.RingReminder
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import io.github.dl4p1n.waypoint.sync.madeUpItem
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reminder hand-off's choices, with a fake PC and the clock held still (docs/design/sync-design.md 3). */
class ReminderHandOffTest {
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val t0 = LocalDateTime.of(2026, 12, 8, 16, 0)

  private fun item(id: Long, title: String = "Made up errand $id") = Item(id, ItemKind.Task, title)

  private fun fired(id: Long) = FiredReminder(item(id), StoredReminder(100 + id, id, t0, message = null), null)

  private fun uid(id: Long) = "1a000000-0000-4000-8000-00000000000$id"

  /** A PC that answers as told, and remembers what it was asked. */
  private class FakeLink(var paired: Boolean = true) : HandOffLink {
    var ringAnswer: suspend (List<SyncMessages.Ringing>) -> String? = { null }
    var checkAnswer: suspend (List<RingReminder>) -> Answer.Checked? = { null }
    val rings = ArrayList<List<SyncMessages.Ringing>>()
    val checks = ArrayList<List<RingReminder>>()
    var asked = 0
    var noRecord = emptySet<Long>()

    override suspend fun paired(): Boolean = paired

    override suspend fun record(itemId: Long): Pair<String, SyncRecord>? {
      asked++
      if (itemId in noRecord) return null
      val uid = "1a000000-0000-4000-8000-00000000000$itemId"
      return uid to madeUpItem(uid, "Made up errand $itemId", "1796745600000-0000-77d0e1aa")
    }

    override suspend fun ring(reminders: List<SyncMessages.Ringing>): String? {
      asked++
      rings += reminders
      return ringAnswer(reminders)
    }

    override suspend fun check(pc: String, reminders: List<RingReminder>): Answer.Checked? {
      asked++
      checks += reminders
      return checkAnswer(reminders)
    }
  }

  private class Seen : HandOffNotices {
    val rang = ArrayList<Long>()
    val quiet = ArrayList<Long>()
    val cleared = ArrayList<Long>()

    override suspend fun ring(fired: List<FiredReminder>, now: LocalDateTime) {
      rang += fired.map { it.item.id }
    }

    override suspend fun quiet(fired: List<FiredReminder>, now: LocalDateTime) {
      quiet += fired.map { it.item.id }
    }

    override suspend fun clear(itemIds: Collection<Long>) {
      cleared += itemIds
    }
  }

  private val link = FakeLink()
  private val seen = Seen()
  private val store = MemoryHandOffStore()
  private val open = HashMap<Long, Item>()
  /** The dose days answered on the phone, as DoseStore.cardSettled would say. Empty, nothing is ever dropped. */
  private val settled = HashSet<Pair<Long, LocalDate>>()
  private val handOff = ReminderHandOff(link, seen, store, openItem = { open[it] }, settled = { id, day -> (id to day) in settled })

  private val today: LocalDate = t0.toLocalDate()

  private fun dose(id: Long) = item(id, "Made up pill $id").copy(dose = true)

  /** A dose's reminder for [day], which a card carries whatever day it rings on. */
  private fun doseFired(id: Long, day: LocalDate = today, followUp: Boolean = false, at: LocalDateTime = t0) =
    FiredReminder(dose(id), StoredReminder(100 + id, id, at, message = null, followUp = followUp), day)

  private fun doses(vararg ids: Long) {
    ids.forEach { open[it] = dose(it) }
    link.ringAnswer = { pc }
  }

  private fun handTo(vararg ids: Long) {
    ids.forEach { open[it] = item(it) }
    link.ringAnswer = { pc }
  }

  private fun checked(vararg each: String, inUse: Boolean = true) = Answer.Checked(each.toList(), inUse)

  @Test
  fun an_unpaired_phone_rings_and_never_asks() = runTest {
    link.paired = false
    handOff.deliver(listOf(fired(1), fired(2)), t0)
    assertEquals(listOf(1L, 2L), seen.rang)
    assertEquals(0, link.asked)
    assertTrue(store.handed.isEmpty())
    assertNull(handOff.nextCheckAt())
  }

  @Test
  fun a_pc_that_cant_be_reached_means_ringing() = runTest {
    link.ringAnswer = { null }
    handOff.deliver(listOf(fired(1)), t0)
    assertEquals(listOf(1L), seen.rang)
    assertTrue(seen.quiet.isEmpty())
  }

  @Test
  fun an_error_while_asking_means_ringing() = runTest {
    link.ringAnswer = { throw IllegalStateException("The made-up PC broke") }
    handOff.deliver(listOf(fired(1)), t0)
    assertEquals(listOf(1L), seen.rang)
  }

  @Test
  fun phone_means_ringing() = runTest {
    // SyncEngine.ring gives null for phone (HandOffEngineTest), as for every answer but pc.
    link.ringAnswer = { null }
    handOff.deliver(listOf(fired(1)), t0)
    assertEquals(listOf(1L), seen.rang)
    assertEquals(1, link.rings.size)
  }

  @Test
  fun pc_posts_quietly_and_sets_the_check_for_5_minutes_later() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    assertTrue(seen.rang.isEmpty())
    assertEquals(listOf(1L), seen.quiet)
    assertEquals(t0.plusMinutes(5), handOff.nextCheckAt())
    val handed = store.handed.single()
    assertEquals(uid(1), handed.item)
    assertEquals("2026-12-08T16:00:00", handed.at)
    assertEquals(pc, handed.pc)
    // Nothing is asked before the check is due.
    handOff.checkDue(t0.plusMinutes(4))
    assertTrue(link.checks.isEmpty())
  }

  @Test
  fun several_reminders_go_in_one_ask() = runTest {
    handTo(1, 2, 3)
    handOff.deliver(listOf(fired(1), fired(2), fired(3)), t0)
    assertEquals(1, link.rings.size)
    assertEquals(listOf(uid(1), uid(2), uid(3)), link.rings.single().map { it.item })
    assertTrue(link.rings.single().all { it.at == "2026-12-08T16:00:00" && it.record.uid == it.item })
    assertEquals(listOf(1L, 2L, 3L), seen.quiet)
    // And they're checked together too.
    link.checkAnswer = { checked("showing", "answered", "not_showing") }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(1, link.checks.size)
    assertEquals(listOf(uid(1), uid(2), uid(3)), link.checks.single().map { it.item })
    assertEquals(listOf(2L), seen.cleared)
    assertEquals(listOf(3L), seen.rang)
    assertEquals(listOf(1L), store.handed.map { it.itemId })
    assertEquals(t0.plusMinutes(10), handOff.nextCheckAt())
  }

  @Test
  fun a_reminder_the_phone_cant_describe_rings_here() = runTest {
    handTo(1, 2)
    link.noRecord = setOf(2L)
    handOff.deliver(listOf(fired(1), fired(2)), t0)
    assertEquals(listOf(uid(1)), link.rings.single().map { it.item })
    assertEquals(listOf(2L), seen.rang)
    assertEquals(listOf(1L), seen.quiet)
  }

  @Test
  fun answered_clears_the_quiet_notice() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { checked("answered") }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L), seen.cleared)
    assertTrue(seen.rang.isEmpty())
    assertNull(handOff.nextCheckAt())
  }

  @Test
  fun not_showing_rings() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { checked("not_showing") }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L), seen.rang)
    assertNull(handOff.nextCheckAt())
  }

  @Test
  fun showing_with_nobody_at_the_pc_rings() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { checked("showing", inUse = false) }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L), seen.rang)
  }

  @Test
  fun a_check_that_cant_reach_the_pc_rings() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { null }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L), seen.rang)
    // An answer that doesn't name every reminder counts as no answer.
    handTo(2, 3)
    handOff.deliver(listOf(fired(2), fired(3)), t0)
    link.checkAnswer = { checked("showing") }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L, 2L, 3L), seen.rang)
  }

  @Test
  fun one_nobody_answers_on_the_pc_rings_here_once_after_2_hours() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { checked("showing") }
    var at = t0.plusMinutes(5)
    while (handOff.nextCheckAt() != null) {
      assertEquals(at, handOff.nextCheckAt())
      handOff.checkDue(at)
      at = at.plusMinutes(5)
    }
    // Checks at 5, 10, ... 120 minutes, and at the last one it rings.
    assertEquals(24, link.checks.size)
    assertEquals(t0.plusMinutes(120), at.minusMinutes(5))
    assertEquals(listOf(1L), seen.rang)
    assertTrue(seen.cleared.isEmpty())
  }

  @Test
  fun a_dose_nobody_answers_on_the_pc_rings_here_after_15_minutes() = runTest {
    handTo(1, 2)
    open[1] = item(1).copy(dose = true)
    handOff.deliver(listOf(fired(1), fired(2)), t0)
    link.checkAnswer = { asked -> Answer.Checked(asked.map { "showing" }, true) }
    handOff.checkDue(t0.plusMinutes(5))
    handOff.checkDue(t0.plusMinutes(10))
    assertTrue(seen.rang.isEmpty())
    handOff.checkDue(t0.plusMinutes(15))
    assertEquals(listOf(1L), seen.rang)
    assertEquals("The other one is still the PC's", listOf(2L), store.handed.map { it.itemId })
  }

  @Test
  fun a_dose_taken_before_its_reminder_rings_isnt_rung_or_handed_over() = runTest {
    doses(1)
    settled += 1L to today
    handOff.deliver(listOf(doseFired(1)), t0)
    assertTrue(seen.rang.isEmpty())
    assertTrue(seen.quiet.isEmpty())
    assertTrue(link.rings.isEmpty())
    assertTrue(store.handed.isEmpty())
    // Nothing of the item's is taken down either: a card up for another of its days stays.
    assertTrue(seen.cleared.isEmpty())

    // The same on a phone that isn't paired.
    link.paired = false
    handOff.deliver(listOf(doseFired(1)), t0)
    assertTrue(seen.rang.isEmpty())
  }

  @Test
  fun of_several_doses_due_at_once_only_the_answered_one_is_left_out() = runTest {
    doses(1, 2, 3)
    settled += 2L to today
    handOff.deliver(listOf(doseFired(1), doseFired(2), doseFired(3)), t0)
    assertEquals(listOf(uid(1), uid(3)), link.rings.single().map { it.item })
    assertEquals(listOf(1L, 3L), seen.quiet)
    assertEquals(listOf(1L, 3L), store.handed.map { it.itemId })

    // And when the PC can't be reached, the other two ring here.
    link.ringAnswer = { null }
    handOff.deliver(listOf(doseFired(1), doseFired(2), doseFired(3)), t0)
    assertEquals(listOf(1L, 3L), seen.rang)
  }

  @Test
  fun the_ring_says_which_day_each_reminder_is_for_and_whether_not_now_brought_it_back() = runTest {
    doses(1)
    handTo(2)
    // Not now at 11:53 PM, back at 12:03 AM: the card is for last night.
    val late = doseFired(1, today.minusDays(1), followUp = true, at = today.atTime(0, 3))
    handOff.deliver(listOf(late, fired(2)), today.atTime(0, 3))
    val sent = link.rings.single()
    assertEquals(listOf(today.minusDays(1).toString() to true, null to false), sent.map { it.day to it.followUp })
    assertEquals(today.minusDays(1).toString(), store.handed.first { it.itemId == 1L }.dueOn)
  }

  @Test
  fun tomorrows_dose_and_a_not_now_still_wanted_ring_though_another_day_is_answered() = runTest {
    doses(1, 2)
    // Today's is taken; the early reminder for tomorrow's and a comeback for a night nobody answered are not.
    settled += 1L to today
    settled += 2L to today
    handOff.deliver(listOf(doseFired(1, today.plusDays(1)), doseFired(2, today.minusDays(1), followUp = true)), t0)
    assertEquals(listOf(1L, 2L), seen.quiet)
    link.checkAnswer = { asked -> Answer.Checked(asked.map { "not_showing" }, true) }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L, 2L), seen.rang)
    assertTrue(seen.cleared.isEmpty())
  }

  @Test
  fun a_dose_taken_on_the_phone_while_the_pc_shows_it_isnt_checked_on_or_rung_again() = runTest {
    doses(1, 2)
    handOff.deliver(listOf(doseFired(1), doseFired(2)), t0)
    // Took it from To do's row, or a sync that brought the PC's answer.
    settled += 1L to today
    link.checkAnswer = { asked -> Answer.Checked(asked.map { "showing" }, true) }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(listOf(RingReminder(uid(2), ReminderHandOff.wire(t0)))), link.checks)
    assertEquals(listOf(1L), seen.cleared)
    handOff.checkDue(t0.plusMinutes(10))
    handOff.checkDue(t0.plusMinutes(15))
    // Only the one nobody answered rings after its 15 minutes.
    assertEquals(listOf(2L), seen.rang)
    assertTrue(store.handed.isEmpty())
  }

  @Test
  fun after_a_sync_a_dose_card_goes_only_once_its_own_day_is_answered() = runTest {
    doses(1, 2, 3, 4)
    handOff.deliver(listOf(doseFired(1), doseFired(2)), t0)
    // 1 and 2 show on the PC, 3 and 4 rang here. The sync says today's 1 and 3 are taken; 4's card is tomorrow's.
    settled += listOf(1L to today, 3L to today, 4L to today)
    val showing = mapOf(1L to today, 2L to today, 3L to today, 4L to today.plusDays(1))
    assertEquals(setOf(1L, 3L), handOff.dropSettled(showing))
    assertEquals(setOf(1L, 3L), seen.cleared.toSet())
    assertEquals(listOf(2L), store.handed.map { it.itemId })

    // Nothing more goes the second time, and the one left is still checked on.
    assertTrue(handOff.dropSettled(showing - setOf(1L, 3L)).isEmpty())
    link.checkAnswer = { asked -> Answer.Checked(asked.map { "showing" }, true) }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(1, link.checks.size)
  }

  @Test
  fun a_card_up_for_another_day_stays_when_the_day_the_pc_took_is_answered() = runTest {
    doses(1)
    // Last night's came back and went to the PC; since then today's early card rang here over its notice.
    handOff.deliver(listOf(doseFired(1, today.minusDays(1), followUp = true)), t0)
    settled += 1L to today.minusDays(1)
    assertTrue(handOff.dropSettled(mapOf(1L to today)).isEmpty())
    assertTrue(seen.cleared.isEmpty())
    assertTrue("The PC isn't asked about last night's again", store.handed.isEmpty())

    // With no card of its own to go by, the notice for the answered day goes.
    handOff.deliver(listOf(doseFired(1, today.minusDays(2), followUp = true)), t0)
    settled += 1L to today.minusDays(2)
    assertEquals(setOf(1L), handOff.dropSettled())
    assertEquals(listOf(1L), seen.cleared)
  }

  @Test
  fun an_undone_took_it_rings_again() = runTest {
    doses(1)
    settled += 1L to today
    handOff.deliver(listOf(doseFired(1)), t0)
    assertTrue(link.rings.isEmpty())
    settled.clear()
    assertTrue(handOff.dropSettled(mapOf(1L to today)).isEmpty())
    handOff.deliver(listOf(doseFired(1, followUp = true)), t0.plusMinutes(10))
    assertEquals(listOf(1L), seen.quiet)
  }

  @Test
  fun when_the_day_cant_be_told_or_asking_fails_the_reminder_rings() = runTest {
    val broken = ReminderHandOff(link, seen, store, openItem = { open[it] }, settled = { _, _ -> throw IllegalStateException("The made-up database broke") })
    link.ringAnswer = { null }
    broken.deliver(listOf(doseFired(1)), t0)
    assertEquals(listOf(1L), seen.rang)
    assertTrue(broken.dropSettled(mapOf(1L to today)).isEmpty())

    // A reminder that carries no day is never dropped, whatever is settled; neither is one kept by an older version.
    val all = ReminderHandOff(link, seen, store, openItem = { open[it] }, settled = { _, _ -> true })
    all.deliver(listOf(fired(2)), t0)
    assertEquals(listOf(1L, 2L), seen.rang)
    handTo(3)
    all.deliver(listOf(fired(3)), t0)
    assertFalse(store.handed.isEmpty())
    assertTrue(all.dropSettled().isEmpty())
    link.checkAnswer = { asked -> Answer.Checked(asked.map { "showing" }, true) }
    all.checkDue(t0.plusMinutes(5))
    assertEquals(1, link.checks.size)
    assertTrue(seen.cleared.isEmpty())
  }

  @Test
  fun an_item_finished_by_sync_is_cleared_without_asking() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    open.remove(1L)
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(1L), seen.cleared)
    assertTrue(link.checks.isEmpty())
    assertTrue(seen.rang.isEmpty())
  }

  @Test
  fun answered_on_the_phone_stops_the_checks() = runTest {
    handTo(1, 2)
    handOff.deliver(listOf(fired(1), fired(2)), t0)
    handOff.forget(listOf(1L))
    link.checkAnswer = { checked("showing") }
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(listOf(uid(2)), link.checks.single().map { it.item })
  }

  @Test
  fun the_whole_ask_is_cut_off_at_3_seconds() = runTest {
    link.ringAnswer = {
      awaitCancellation()
    }
    handOff.deliver(listOf(fired(1)), t0)
    assertEquals(3_000, currentTime)
    assertEquals(listOf(1L), seen.rang)
  }

  @Test
  fun an_answer_just_inside_3_seconds_counts() = runTest {
    handTo(1)
    link.ringAnswer = {
      delay(2_900)
      pc
    }
    handOff.deliver(listOf(fired(1)), t0)
    assertEquals(listOf(1L), seen.quiet)
  }

  @Test
  fun a_check_is_cut_off_at_3_seconds_and_rings() = runTest {
    handTo(1)
    handOff.deliver(listOf(fired(1)), t0)
    link.checkAnswer = { awaitCancellation() }
    val before = currentTime
    handOff.checkDue(t0.plusMinutes(5))
    assertEquals(3_000, currentTime - before)
    assertEquals(listOf(1L), seen.rang)
  }

  @Test
  fun handed_reminders_survive_in_their_file() {
    val dir = java.nio.file.Files.createTempDirectory("hand-off").toFile()
    try {
      val file = java.io.File(dir, "reminder-handoff.json")
      val a = Handed(1, uid(1), "2026-12-08T16:00:00", pc, 101, "2026-12-08T16:00:00", "Made up note", true, false, "2026-12-08", "2026-12-08T16:00:00", "2026-12-08T16:05:00")
      FileHandOffStore(file).save(listOf(a))
      assertEquals(listOf(a), FileHandOffStore(file).load())
      FileHandOffStore(file).save(emptyList())
      assertTrue(!file.exists())
      assertEquals(emptyList<Handed>(), FileHandOffStore(file).load())
    } finally {
      dir.deleteRecursively()
    }
  }
}
