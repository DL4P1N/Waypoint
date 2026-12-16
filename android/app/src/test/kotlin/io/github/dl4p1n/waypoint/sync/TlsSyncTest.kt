package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.sync.engine.Connector
import io.github.dl4p1n.waypoint.sync.engine.Finder
import io.github.dl4p1n.waypoint.sync.engine.PairOutcome
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.PinMismatch
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Android's pieces of the shared sync engine over real pinned TLS, against the stand-in PC listener: [TlsConnector]
 * (the pin is the only trust, and a certificate that isn't pinned hears nothing), and the identity file in a real
 * folder. The engine's own rules are checked in the shared module (SyncEngineTest, HandOffEngineTest there).
 */
class TlsSyncTest {
  private lateinit var dir: File
  private lateinit var listener: FakeListener
  private val store = MemoryStore()
  private var clockDevice: String? = null
  private val opened = AtomicInteger()
  private var found: Map<String, List<Endpoint>> = emptyMap()
  private lateinit var identity: SyncIdentityFile
  private var nowMs = System.currentTimeMillis()

  private val tls = TlsConnector(connectMs = 1500, readMs = 30_000)
  private val connector = Connector { endpoint, pins, seen ->
    opened.incrementAndGet()
    tls.open(endpoint, pins, seen)
  }

  private fun engine() =
    SyncEngine(
      identity = identity,
      data =
        object : SyncData {
          override val store = this@TlsSyncTest.store

          override suspend fun turnOn(now: Instant) {
            clockDevice = identity.device!!.take(8)
          }

          override suspend fun clockDevice() = clockDevice
        },
      connector = connector,
      finder = { Finder { key, value, _ -> found["$key=$value"].orEmpty() } },
      reach = { NetworkReach(lan = true, vpn = false) },
      now = { Instant.fromEpochMilliseconds(nowMs) },
      phoneName = { "Test phone" },
      app = "1.0",
      findMs = 100,
    )

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("tls-sync").toFile()
    identity = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), MemoryBox())
    listener = FakeListener(javaClass.getResourceAsStream("/fake-listener.p12")!!)
    listener.nowMs = { nowMs }
  }

  @After
  fun tearDown() {
    listener.close()
    dir.deleteRecursively()
  }

  private fun invite() = listener.invite(PairCrypto.random(8), PairCrypto.random(32))

  private fun pair(): PairOutcome = runBlocking { engine().pair(invite()) }

  private fun ringing(n: Int) = SyncMessages.Ringing("1a000000-0000-4000-8000-00000000000$n", "2026-12-08T16:00:00", madeUpItem("1a000000-0000-4000-8000-00000000000$n", "Made up errand $n", "1796745600000-0000-77d0e1aa"))

  @Test
  fun the_pinned_certificate_connects_and_another_is_refused_before_anything_is_sent() = runBlocking {
    val at = Endpoint("127.0.0.1", listener.port)
    var seen: ByteArray? = null
    tls.open(at, listOf(listener.fingerprint)) { seen = it }.close()
    assertArrayEquals(listener.fingerprint, seen)
    seen = null
    try {
      tls.open(at, listOf(PairCrypto.random(32))) { seen = it }.close()
      fail("A certificate that isn't pinned must not connect")
    } catch (_: PinMismatch) {}
    // The phone still heard the certificate, so a typed code can learn it, but sent nothing.
    assertArrayEquals(listener.fingerprint, seen)
    assertTrue(listener.heard.isEmpty())
  }

  @Test
  fun pairing_with_the_qr_logs_in_and_runs_the_first_sync() = runBlocking {
    store.feed += 1L to madeUpItem("1a000000-0000-4000-8000-000000000001", "Made up errand", "1796745600000-0000-77d0e1aa")
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000001", "Made up thing 1", "1796742060000-0000-3f2a9c1b"))
    assertEquals(PairOutcome.Paired("Desk PC"), engine().pair(invite()))
    assertEquals(PairState.PAIRED, engine().pairState())
    assertEquals(listOf("Made up errand"), listener.merged.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content })
    assertEquals(listOf("7a000000-0000-4000-8000-000000000001"), store.merged.map { it.uid })
    // The pair message carries the verifier, never the key.
    val pairMessage = listener.heard.first()
    assertEquals("pair", pairMessage.text("type"))
    assertNull(pairMessage["key"])
    assertEquals(listener.device, identity.peer)
    assertNotNull(identity.syncedAt)
  }

  @Test
  fun a_listener_with_another_certificate_hears_nothing() = runBlocking {
    val stranger = FakeListener(javaClass.getResourceAsStream("/stranger.p12")!!)
    try {
      val real = invite()
      val spoofed = PairInvite(1, real.group, real.device, real.name, real.fingerprint, real.key, real.id, listOf("127.0.0.1"), stranger.port, real.expires)
      assertEquals(PairOutcome.Problem(SyncWords.WRONG_PC), engine().pair(spoofed))
      assertTrue(stranger.heard.isEmpty())
      assertEquals(0, stranger.handshakes.get())
      assertEquals(PairState.UNPAIRED, engine().pairState())
    } finally {
      stranger.close()
    }
  }

  @Test
  fun a_typed_code_finds_the_pc_learns_its_certificate_and_pairs() = runBlocking {
    val code = TypedCode.parse("1WF2-TF2B-B9MQ-H1WP")!!
    val typed = PairCrypto.typed(code)
    listener.showCode(typed.id, typed.key, group = ByteArray(0))
    found = mapOf("t=${typed.find}" to listOf(Endpoint("127.0.0.1", listener.port)))
    assertEquals(PairOutcome.Paired("Desk PC"), engine().pairTyped(code))
    assertEquals(B64.encode(listener.group), identity.group)
    // The first connection only learned the certificate: the listener heard nothing on it.
    assertEquals("pair", listener.heard.first().text("type"))
  }

  @Test
  fun a_later_sync_and_a_ring_use_the_same_pinned_connection_kind() = runBlocking {
    pair()
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000002", "Made up thing 2", "1796742120000-0000-3f2a9c1b"))
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertNull(status.problem)
    assertTrue(store.merged.any { it.uid == "7a000000-0000-4000-8000-000000000002" })
    assertEquals(listener.device, engine().ring(listOf(ringing(1), ringing(2))))
    assertEquals(2, listener.showing.size)
  }

  @Test
  fun stop_syncing_tells_the_pc_and_the_identity_file_says_unpaired() = runBlocking {
    pair()
    engine().stop()
    assertEquals(PairState.UNPAIRED, engine().pairState())
    assertTrue(listener.members.devices.single { it.kind == "phone" }.removed)
    assertTrue(identity.exists)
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
    identity.setLastGood(Endpoint("127.0.0.1", silent.localPort))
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
