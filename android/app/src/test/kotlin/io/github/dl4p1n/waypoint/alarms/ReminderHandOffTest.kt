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
import java.time.LocalDateTime
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
  private val handOff = ReminderHandOff(link, seen, store, openItem = { open[it] })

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
