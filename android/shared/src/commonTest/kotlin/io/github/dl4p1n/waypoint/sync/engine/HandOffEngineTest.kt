package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** The reminder hand-off's ask against the stand-in PC listener (docs/design/sync-design.md 3). */
class HandOffEngineTest {
  private val network = FakeNetwork()
  private val listener = FakeListener(FakeListener.fingerprintOf("desk")).also(network::add)
  private val identity = SyncIdentityFile(MemoryTextStorage(), MemoryBox())
  private val store = MemoryStore()
  private var clockDevice: String? = null

  private fun engine() =
    SyncEngine(
      identity = identity,
      data =
        object : SyncData {
          override val store = this@HandOffEngineTest.store

          override suspend fun turnOn(now: Instant) {
            clockDevice = identity.device!!.take(8)
          }

          override suspend fun clockDevice() = clockDevice
        },
      connector = network.connector,
      finder = { error("The hand-off never looks for the PC by mDNS") },
      reach = { NetworkReach(lan = true, vpn = false) },
      now = { Clock.System.now() },
      phoneName = { "Test phone" },
      app = "1.0",
    )

  private fun pair() = runBlocking { engine().pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) }

  private fun ringing(n: Int) =
    SyncMessages.Ringing("1a000000-0000-4000-8000-00000000000$n", "2026-12-08T16:00:00", madeUpItem("1a000000-0000-4000-8000-00000000000$n", "Made up errand $n", "1796745600000-0000-77d0e1aa"))

  @Test
  fun an_unpaired_phone_never_asks() = runBlocking<Unit> {
    assertNull(engine().ring(listOf(ringing(1))))
    assertNull(engine().check("3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b", listOf(RingReminder("x", "2026-12-08T16:00:00"))))
    assertEquals(0, network.opens)
    assertEquals(0, listener.connections.get())
  }

  @Test
  fun a_pc_in_use_takes_several_reminders_in_one_ask() = runBlocking<Unit> {
    pair()
    val before = listener.connections.get()
    val pc = engine().ring(listOf(ringing(1), ringing(2), ringing(3)))
    assertEquals(listener.device, pc)
    assertEquals(before + 1, listener.connections.get())
    val types = listener.heardTypes()
    assertEquals(1, types.count { it == "ring" })
    assertEquals(3, listener.showing.size)
    // No push or pull: the ask is only hello, ring and bye.
    assertEquals(listOf("ring", "bye"), types.takeLastWhile { it != "hello" })
  }

  @Test
  fun the_day_and_follow_up_mark_go_with_the_ring_and_a_pc_that_doesnt_know_them_answers_as_before() = runBlocking<Unit> {
    pair()
    // The stand-in reads only item and at, as a PC from before these were sent does.
    val late = ringing(1).copy(at = "2026-12-08T00:03:00", day = "2026-12-07", followUp = true)
    assertEquals(listener.device, engine().ring(listOf(late, ringing(2))))
    assertEquals(listOf(RingReminder(late.item, late.at), RingReminder(ringing(2).item, ringing(2).at)), listener.showing.toList())

    val sent = (listener.heard.last { (it["type"] as? JsonPrimitive)?.content == "ring" }["reminders"] as JsonArray).map { it.jsonObject }
    assertEquals(JsonPrimitive("2026-12-07"), sent[0]["day"])
    assertEquals(JsonPrimitive(true), sent[0]["follow_up"])
    // One with neither is sent exactly as it always was.
    assertEquals(setOf("item", "at", "record"), sent[1].keys)
    assertEquals(setOf("item", "at", "day", "follow_up", "record"), sent[0].keys)
  }

  @Test
  fun an_answer_with_fields_this_phone_doesnt_know_reads_as_it_always_did() {
    val rang = buildJsonObject {
      put("type", "ring")
      put("answer", "pc")
      put("in_use", true)
      put("idle_seconds", 12)
      put("each", JsonArray(listOf(JsonPrimitive("answered"))))
      put("something_new", JsonObject(mapOf("day" to JsonPrimitive("2026-12-07"))))
    }
    assertEquals(Answer.Rang("pc", true, 12), SyncMessages.read(rang))
    val checked = buildJsonObject {
      put("type", "check")
      put("each", JsonArray(listOf(JsonPrimitive("answered"), JsonPrimitive("showing"))))
      put("in_use", true)
      put("days", JsonArray(listOf(JsonPrimitive("2026-12-07"))))
    }
    assertEquals(Answer.Checked(listOf("answered", "showing"), true), SyncMessages.read(checked))
  }

  @Test
  fun nobody_at_the_pc_means_the_phone_rings() = runBlocking<Unit> {
    pair()
    listener.idleSeconds = 120
    assertNull(engine().ring(listOf(ringing(1))))
    listener.idleSeconds = 5
    listener.locked = true
    assertNull(engine().ring(listOf(ringing(1))))
  }

  @Test
  fun bedtime_asks_whether_the_pc_is_in_use() = runBlocking<Unit> {
    assertEquals(false, engine().pcInUse())
    pair()
    assertEquals(true, engine().pcInUse())
    listener.idleSeconds = 300
    assertEquals(false, engine().pcInUse())
  }

  @Test
  fun check_says_what_became_of_each_card() = runBlocking<Unit> {
    pair()
    val a = RingReminder("1a000000-0000-4000-8000-000000000001", "2026-12-08T16:00:00")
    val b = RingReminder("1a000000-0000-4000-8000-000000000002", "2026-12-08T16:00:00")
    val c = RingReminder("1a000000-0000-4000-8000-000000000003", "2026-12-08T16:00:00")
    listener.showing += a
    listener.answered += b
    val answer = engine().check(listener.device, listOf(a, b, c))!!
    assertEquals(listOf("showing", "answered", "not_showing"), answer.each)
    assertTrue(answer.inUse)
    // A PC that isn't in the member list can't be asked.
    assertNull(engine().check("00000000000000000000000000000000", listOf(a)))
  }

  @Test
  fun a_pc_that_cant_be_reached_or_refuses_means_ringing() = runBlocking<Unit> {
    pair()
    // The phone was removed: refused, so it rings.
    listener.members = listener.members.copy(devices = listener.members.devices.map { if (it.kind == "phone") it.copy(removed = true) else it })
    assertNull(engine().ring(listOf(ringing(1))))
    // The PC is off.
    listener.close()
    assertNull(engine().ring(listOf(ringing(1))))
  }

  @Test
  fun the_whole_ask_is_cut_off_at_3_seconds() = runBlocking<Unit> {
    pair()
    listener.answerDelayMs = 10_000
    val started = TimeSource.Monotonic.markNow()
    assertNull(engine().ring(listOf(ringing(1))))
    val tookMs = started.elapsedNow().inWholeMilliseconds
    assertTrue(tookMs in 2_900..3_900, "Took $tookMs ms")
  }

  @Test
  fun a_listener_that_never_finishes_the_handshake_is_cut_off_too() = runBlocking<Unit> {
    pair()
    // Something takes the connection on another port and then says nothing at all.
    val silent = FakeListener(FakeListener.fingerprintOf("silent"), Endpoint("192.0.2.10", 5282)).also { it.silent = true }.also(network::add)
    identity.setLastGood(silent.endpoint)
    listener.close()
    val started = TimeSource.Monotonic.markNow()
    assertNull(engine().ring(listOf(ringing(1))))
    assertTrue(started.elapsedNow().inWholeMilliseconds < 3_900)
    assertEquals(1, silent.connections.get())
  }
}
