package io.github.dl4p1n.waypoint.sync

import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The reminder hand-off's ask over real pinned TLS, against the stand-in PC listener (docs/sync-design.md 3). */
class HandOffEngineTest {
  private lateinit var dir: File
  private lateinit var listener: FakeListener
  private lateinit var identity: SyncIdentityFile
  private val store = MemoryStore()
  private var clockDevice: String? = null
  private val opened = AtomicInteger()
  private val tls = TlsConnector(connectMs = 1500, readMs = 30_000)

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
      connector = { endpoint, pins, seen ->
        opened.incrementAndGet()
        tls.open(endpoint, pins, seen)
      },
      finder = { error("The hand-off never looks for the PC by mDNS") },
      reach = { NetworkReach(lan = true, vpn = false) },
      now = { Instant.now() },
      phoneName = { "Test phone" },
      app = "1.0",
    )

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("hand-off").toFile()
    identity = SyncIdentityFile(File(dir, "sync-identity.json"), MemoryBox())
    listener = FakeListener(javaClass.getResourceAsStream("/fake-listener.p12")!!)
  }

  @After
  fun tearDown() {
    listener.close()
    dir.deleteRecursively()
  }

  private fun pair() = runBlocking { engine().pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) }

  private fun ringing(n: Int) = SyncMessages.Ringing("1a000000-0000-4000-8000-00000000000$n", "2026-12-08T16:00:00", madeUpItem("1a000000-0000-4000-8000-00000000000$n", "Made up errand $n", "1796745600000-0000-77d0e1aa"))

  @Test
  fun an_unpaired_phone_never_asks() = runBlocking {
    assertNull(engine().ring(listOf(ringing(1))))
    assertNull(engine().check("3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b", listOf(RingReminder("x", "2026-12-08T16:00:00"))))
    assertEquals(0, opened.get())
    assertEquals(0, listener.connections.get())
  }

  @Test
  fun a_pc_in_use_takes_several_reminders_in_one_ask() = runBlocking {
    pair()
    val before = listener.connections.get()
    val pc = engine().ring(listOf(ringing(1), ringing(2), ringing(3)))
    assertEquals(listener.device, pc)
    assertEquals(before + 1, listener.connections.get())
    val rings = listener.heard.filter { it.text("type") == "ring" }
    assertEquals(1, rings.size)
    assertEquals(3, listener.showing.size)
    // No push or pull: the ask is only hello, ring and bye.
    assertTrue(listener.heard.takeLastWhile { it.text("type") != "hello" }.map { it.text("type") } == listOf("ring", "bye"))
  }

  @Test
  fun nobody_at_the_pc_means_the_phone_rings() = runBlocking {
    pair()
    listener.idleSeconds = 120
    assertNull(engine().ring(listOf(ringing(1))))
    listener.idleSeconds = 5
    listener.locked = true
    assertNull(engine().ring(listOf(ringing(1))))
  }

  @Test
  fun check_says_what_became_of_each_card() = runBlocking {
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
  fun a_pc_that_cant_be_reached_or_refuses_means_ringing() = runBlocking {
    pair()
    // The phone was removed: refused, so it rings.
    listener.members = listener.members.copy(devices = listener.members.devices.map { if (it.kind == "phone") it.copy(removed = true) else it })
    assertNull(engine().ring(listOf(ringing(1))))
    // The PC is off.
    listener.close()
    assertNull(engine().ring(listOf(ringing(1))))
  }

  @Test
  fun the_whole_ask_is_cut_off_at_3_seconds() = runBlocking {
    pair()
    listener.answerDelayMs = 10_000
    val started = System.nanoTime()
    assertNull(engine().ring(listOf(ringing(1))))
    val tookMs = (System.nanoTime() - started) / 1_000_000
    assertTrue("Took $tookMs ms", tookMs in 2_900..3_900)
  }

  @Test
  fun a_listener_that_never_finishes_the_handshake_is_cut_off_too() = runBlocking {
    pair()
    // Something takes the connection on the PC's port and then says nothing at all.
    val silent = ServerSocket(0)
    val endpoint = Endpoint("127.0.0.1", silent.localPort)
    identity.setLastGood(endpoint)
    val accepted = Thread { runCatching { silent.accept(); Thread.sleep(20_000) } }.apply { isDaemon = true; start() }
    try {
      listener.close()
      val started = System.nanoTime()
      assertNull(engine().ring(listOf(ringing(1))))
      assertTrue((System.nanoTime() - started) / 1_000_000 < 3_900)
    } finally {
      silent.close()
      accepted.interrupt()
    }
  }
}
