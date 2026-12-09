package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncStore
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A key box that only opens what this "install" sealed, like a Keystore key that stays on one phone. */
class MemoryBox(private val install: Byte = 1) : KeyBox {
  var forgotten = false

  override fun seal(plain: ByteArray) = byteArrayOf(install) + plain

  override fun open(sealed: ByteArray) = if (!forgotten && sealed.firstOrNull() == install) sealed.copyOfRange(1, sealed.size) else null

  override fun forget() {
    forgotten = true
  }
}

/** The phone's synced data in memory: a feed to push, and what was merged from the PC. */
class MemoryStore : SyncStore {
  var epoch = "cGhvbmUgZmVlZCBlcG9jaA"
  val feed = ArrayList<Pair<Long, SyncRecord>>()
  val merged = ArrayList<SyncRecord>()
  private val staged = ArrayList<SyncRecord>()
  val cursors = HashMap<String, SyncCursor>()

  override suspend fun device() = error("not used")

  override suspend fun epoch() = epoch

  override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int): SyncPage {
    val reset = since.epoch != epoch
    val from = if (reset) 0 else since.seq
    val page = feed.filter { it.first > from }.take(maxRecords)
    val more = feed.count { it.first > from } > page.size
    return SyncPage(page.map { it.second }, page.lastOrNull()?.first ?: from, more, reset)
  }

  override suspend fun stage(peer: String, records: List<SyncRecord>) {
    staged += records
  }

  override suspend fun dropStaged(peer: String) = staged.clear()

  override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant): SyncMergeResult {
    merged += staged
    val n = staged.size
    staged.clear()
    cursors[peer] = through
    return SyncMergeResult(n, emptyList(), null)
  }

  override suspend fun cursorFor(peer: String) = cursors[peer]
}

fun madeUpItem(uid: String, title: String, stamp: String) =
  SyncRecord(
    "items",
    uid,
    stamp,
    null,
    mapOf(
      "kind" to SyncGroup(stamp, null, buildJsonObject { put("kind", "Task") }),
      "text" to SyncGroup(stamp, null, buildJsonObject {
        put("title", title)
        put("body", JsonPrimitive(null as String?))
        put("edited_at", JsonPrimitive(null as String?))
      }),
    ),
  )

class SyncEngineTest {
  private lateinit var dir: File
  private lateinit var listener: FakeListener
  private val store = MemoryStore()
  private var clockDevice: String? = null
  private val opened = AtomicInteger()
  private val finders = AtomicInteger()
  private var found: Map<String, List<Endpoint>> = emptyMap()
  private var box = MemoryBox()
  private lateinit var identity: SyncIdentityFile
  private var paired = 0
  private var stopped = 0
  private var nowMs = System.currentTimeMillis()

  private val tls = TlsConnector(connectMs = 1500, readMs = 5000)
  private val connector = Connector { endpoint, pins, seen ->
    opened.incrementAndGet()
    tls.open(endpoint, pins, seen)
  }

  private fun engine(reach: NetworkReach = NetworkReach(lan = true, vpn = false)) =
    SyncEngine(
      identity = identity,
      data =
        object : SyncData {
          override val store = this@SyncEngineTest.store

          override suspend fun turnOn(now: Instant) {
            clockDevice = identity.device!!.take(8)
          }

          override suspend fun clockDevice() = clockDevice
        },
      connector = connector,
      finder = {
        finders.incrementAndGet()
        Finder { key, value, _ -> found["$key=$value"].orEmpty() }
      },
      reach = { reach },
      now = { Instant.ofEpochMilli(nowMs) },
      phoneName = { "Test phone" },
      app = "1.0",
      onPaired = { paired++ },
      onStopped = { stopped++ },
      findMs = 100,
    )

  @Before
  fun setUp() {
    dir = Files.createTempDirectory("sync-engine").toFile()
    identity = SyncIdentityFile(File(dir, "sync-identity.json"), box)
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

  @Test
  fun an_unpaired_phone_makes_no_socket_and_never_looks_for_the_pc() = runBlocking {
    val engine = engine()
    val status = engine.syncNow()
    assertEquals(PairState.UNPAIRED, status.state)
    assertEquals(0, opened.get())
    assertEquals(0, finders.get())
    assertEquals(0, listener.connections.get())
  }

  @Test
  fun pairing_with_the_qr_logs_in_and_runs_the_first_sync() = runBlocking {
    store.feed += 1L to madeUpItem("1a000000-0000-4000-8000-000000000001", "Made up errand", "1796745600000-0000-77d0e1aa")
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000001", "Made up thing 1", "1796742060000-0000-3f2a9c1b"))
    val outcome = engine().pair(invite())
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertEquals(PairState.PAIRED, engine().pairState())
    assertEquals(1, paired)
    assertEquals(listOf("Made up errand"), listener.merged.map { it.groups.getValue("text").value["title"]!!.let { t -> (t as JsonPrimitive).content } })
    assertEquals(listOf("7a000000-0000-4000-8000-000000000001"), store.merged.map { it.uid })
    // The pair message carries the verifier, never the key.
    val pairMessage = listener.heard.first()
    assertEquals("pair", (pairMessage["type"] as JsonPrimitive).content)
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
      val outcome = engine().pair(spoofed)
      assertEquals(PairOutcome.Problem(SyncWords.WRONG_PC), outcome)
      assertTrue(stranger.heard.isEmpty())
      assertEquals(0, stranger.handshakes.get())
      assertEquals(PairState.UNPAIRED, engine().pairState())
    } finally {
      stranger.close()
    }
  }

  @Test
  fun a_used_code_and_a_code_that_ran_out_say_so() = runBlocking {
    val code = invite()
    assertEquals(PairOutcome.Paired("Desk PC"), engine().pair(code))
    identity.forget()
    assertEquals(PairOutcome.Problem(SyncWords.USED), engine().pair(code))
    val late = invite()
    nowMs += 601_000
    assertEquals(PairOutcome.Problem(SyncWords.EXPIRED), engine().pair(late))
  }

  @Test
  fun nothing_answering_says_it_couldnt_reach_the_pc() = runBlocking {
    val code = invite()
    listener.close()
    assertEquals(PairOutcome.Problem(SyncWords.UNREACHABLE), engine().pair(code))
  }

  @Test
  fun a_typed_code_finds_the_pc_learns_its_certificate_and_pairs() = runBlocking {
    val code = TypedCode.parse("1WF2-TF2B-B9MQ-H1WP")!!
    val typed = PairCrypto.typed(code)
    listener.showCode(typed.id, typed.key, group = ByteArray(0))
    found = mapOf("t=${typed.find}" to listOf(Endpoint("127.0.0.1", listener.port)))
    val outcome = engine().pairTyped(code)
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertEquals(B64.encode(listener.group), identity.group)
    // The first connection only learned the certificate: the listener heard nothing on it.
    assertEquals("pair", (listener.heard.first()["type"] as JsonPrimitive).content)
  }

  @Test
  fun a_later_sync_uses_the_address_that_worked_and_takes_new_changes() = runBlocking {
    pair()
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000002", "Made up thing 2", "1796742120000-0000-3f2a9c1b"))
    val before = opened.get()
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertNull(status.problem)
    assertEquals(before + 1, opened.get())
    assertEquals(0, finders.get())
    assertTrue(store.merged.any { it.uid == "7a000000-0000-4000-8000-000000000002" })
  }

  @Test
  fun clocks_seven_minutes_apart_still_sync_with_a_note() = runBlocking {
    pair()
    listener.nowMs = { nowMs + 7 * 60_000 }
    val status = engine().syncNow()
    assertEquals(7L, status.clockNote)
  }

  @Test
  fun a_removed_phone_forgets_its_key_and_says_so() = runBlocking {
    pair()
    listener.members = listener.members.copy(devices = listener.members.devices.map { if (it.kind == "phone") it.copy(removed = true) else it })
    val status = engine().syncNow()
    assertEquals(PairState.UNPAIRED, status.state)
    assertEquals("removed", status.problem)
    assertEquals(SyncWords.REMOVED, SyncProblems.words(status.problem!!, "Desk PC"))
    assertFalse(identity.hasKey)
    assertEquals(1, stopped)
  }

  @Test
  fun a_pc_that_cant_be_reached_leaves_changes_waiting() = runBlocking {
    pair()
    listener.close()
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertEquals("not_near", status.problem)
    assertEquals(SyncWords.NOT_NEAR, SyncProblems.words("not_near", "Desk PC"))
    // It asked mDNS once the known addresses didn't answer.
    assertEquals(1, finders.get())
  }

  @Test
  fun off_wifi_and_off_vpn_no_home_address_is_tried() = runBlocking {
    pair()
    val before = opened.get()
    engine(NetworkReach(lan = false, vpn = false)).syncNow()
    assertEquals(before, opened.get())
    assertEquals(0, finders.get())
  }

  @Test
  fun a_key_that_cant_be_opened_here_asks_to_pair_again() = runBlocking {
    pair()
    // The same file on another install: its Keystore key isn't there.
    val elsewhere = SyncIdentityFile(File(dir, "sync-identity.json"), MemoryBox(install = 2))
    identity = elsewhere
    val status = engine().refresh()
    assertEquals(PairState.RESTORED, status.state)
    assertEquals(SyncWords.RESTORED, SyncProblems.words(status.problem!!, "Desk PC"))
    val before = opened.get()
    engine().syncNow()
    assertEquals(before, opened.get())
  }

  @Test
  fun a_database_restored_without_its_identity_asks_to_pair_again() = runBlocking {
    clockDevice = "77d0e1aa"
    assertEquals(PairState.RESTORED, engine().pairState())
  }

  @Test
  fun stop_syncing_tells_the_pc_and_forgets_the_key_but_keeps_the_data() = runBlocking {
    pair()
    engine().stop()
    assertEquals(1, stopped)
    assertEquals(PairState.UNPAIRED, engine().pairState())
    assertTrue(listener.members.devices.single { it.kind == "phone" }.removed)
    // The change log stays on, and that doesn't read as a restore.
    assertNotNull(clockDevice)
    assertTrue(identity.exists)
  }
}
