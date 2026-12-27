package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.PairInvite
import io.github.dl4p1n.waypoint.sync.TypedCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive

/** The shared engine against the stand-in PC listener on a made-up network: pairing, syncing, and what each ending says. */
class SyncEngineTest {
  private val network = FakeNetwork()
  private val listener = FakeListener(FakeListener.fingerprintOf("desk")).also(network::add)
  private val store = MemoryStore()
  private var clockDevice: String? = null
  private var changeSeq = 0L
  private val finders = Counter()
  private var found: Map<String, List<Endpoint>> = emptyMap()
  private val file = MemoryTextStorage()
  private val box = MemoryBox()
  private var identity = SyncIdentityFile(file, box)
  private var paired = 0
  private var stopped = 0
  private var nowMs = Clock.System.now().toEpochMilliseconds()

  init {
    listener.nowMs = { nowMs }
  }

  private fun engine(
    reach: NetworkReach = NetworkReach(lan = true, vpn = false),
    onPaired: () -> Unit = { paired++ },
    onStopped: () -> Unit = { stopped++ },
  ) =
    SyncEngine(
      identity = identity,
      data =
        object : SyncData {
          override val store = this@SyncEngineTest.store

          override suspend fun turnOn(now: Instant) {
            clockDevice = identity.device!!.take(8)
          }

          override suspend fun clockDevice() = clockDevice

          override suspend fun localChangeSeq() = changeSeq
        },
      connector = network.connector,
      finder = {
        finders.increment()
        Finder { key, value, _ -> if (network.localNetworkOff) throw LocalNetworkDenied() else found["$key=$value"].orEmpty() }
      },
      reach = { reach },
      now = { Instant.fromEpochMilliseconds(nowMs) },
      phoneName = { "Test phone" },
      app = "1.0",
      onPaired = onPaired,
      onStopped = onStopped,
      findMs = 100,
    )

  private fun invite() = listener.invite(PairCrypto.random(8), PairCrypto.random(32))

  private fun pair(): PairOutcome = runBlocking { engine().pair(invite()) }

  @Test
  fun an_unpaired_phone_makes_no_socket_and_never_looks_for_the_pc() = runBlocking<Unit> {
    val status = engine().syncNow()
    assertEquals(PairState.UNPAIRED, status.state)
    assertEquals(0, network.opens)
    assertEquals(0, finders.get())
    assertEquals(0, listener.connections.get())
  }

  @Test
  fun pairing_with_the_qr_logs_in_and_runs_the_first_sync() = runBlocking<Unit> {
    store.feed += 1L to madeUpItem("1a000000-0000-4000-8000-000000000001", "Made up errand", "1796745600000-0000-77d0e1aa")
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000001", "Made up thing 1", "1796742060000-0000-3f2a9c1b"))
    val outcome = engine().pair(invite())
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertEquals(PairState.PAIRED, engine().pairState())
    assertEquals(1, paired)
    assertEquals(listOf("Made up errand"), listener.merged.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content })
    assertEquals(listOf("7a000000-0000-4000-8000-000000000001"), store.merged.map { it.uid })
    // The pair message carries the verifier, never the key.
    val pairMessage = listener.heard.first()
    assertEquals("pair", (pairMessage["type"] as JsonPrimitive).content)
    assertNull(pairMessage["key"])
    assertEquals(listener.device, identity.peer)
    assertNotNull(identity.syncedAt)
    // The identity file keeps the key only as the box sealed it.
    val key = identity.deviceKey()!!
    assertFalse(file.read()!!.contains(B64.encode(key)))
  }

  private fun phonesOnThePc() = listener.members.devices.filter { it.kind == "phone" && !it.removed }

  private fun pairMessages() = listener.heard.filter { (it["type"] as JsonPrimitive).content == "pair" }

  @Test
  fun a_pairing_whose_answer_is_lost_is_asked_again_as_the_same_device() = runBlocking<Unit> {
    listener.losePairedAnswers = 1
    val outcome = engine().pair(invite())
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertEquals(PairState.PAIRED, engine().pairState())
    val asked = pairMessages()
    assertEquals(2, asked.size, "The pairing was asked again on a new connection")
    assertEquals(asked[0]["device"], asked[1]["device"])
    assertEquals(asked[0]["verifier"], asked[1]["verifier"])
    assertEquals(listOf(identity.device), phonesOnThePc().map { it.id }, "The PC holds this phone once")
    assertNotNull(identity.syncedAt)
  }

  @Test
  fun a_pairing_that_never_hears_back_says_so_and_the_next_one_takes_its_place_on_the_pc() = runBlocking<Unit> {
    val engine = engine()
    listener.losePairedAnswers = 2
    assertEquals(PairOutcome.Problem(SyncWords.UNREACHABLE), engine.pair(invite()))
    assertEquals(PairState.UNPAIRED, engine.pairState())
    assertEquals(0, paired)
    val leftOnThePc = phonesOnThePc().single().id

    // A new code on the PC: the phone pairs as the device the PC already took, so the PC holds it once.
    assertEquals(PairOutcome.Paired("Desk PC"), engine.pair(invite()))
    assertEquals(leftOnThePc, identity.device)
    assertEquals(listOf(identity.device), phonesOnThePc().map { it.id })
    assertEquals(1, paired)
  }

  @Test
  fun a_pc_from_before_this_refuses_the_second_ask_and_a_new_code_still_pairs() = runBlocking<Unit> {
    val engine = engine()
    listener.answersPairAgain = false
    listener.losePairedAnswers = 1
    val first = engine.pair(invite())
    assertTrue(first is PairOutcome.Problem, "The older PC says the code was used: $first")
    assertEquals(PairState.UNPAIRED, engine.pairState())
    assertEquals(PairOutcome.Paired("Desk PC"), engine.pair(invite()))
    assertEquals(listOf(identity.device), phonesOnThePc().map { it.id })
  }

  @Test
  fun a_sync_covers_the_changes_made_before_it_and_not_after() = runBlocking<Unit> {
    assertTrue(pair() is PairOutcome.Paired)
    val engine = engine()
    changeSeq = 5
    assertTrue(engine.changesUnsent(), "A change made since pairing hasn't been sent")
    engine.syncNow()
    assertFalse(engine.changesUnsent(), "The sync read every change up to its start")
    changeSeq = 6
    assertTrue(engine.changesUnsent(), "A change made after it is still to send")
  }

  @Test
  fun a_key_that_cant_be_read_yet_is_not_a_restore_and_the_sync_waits() = runBlocking<Unit> {
    assertTrue(pair() is PairOutcome.Paired)
    val syncedAt = identity.syncedAt
    val opens = network.opens
    box.locked = true
    nowMs += 60_000
    assertEquals(PairState.PAIRED, engine().pairState())
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertNull(status.problem)
    assertEquals(opens, network.opens)
    assertEquals(syncedAt, identity.syncedAt)
    assertFalse(engine().pcInUse(withinMs = 1_000))
    assertEquals(opens, network.opens)
    // Once the phone is unlocked, the next sync goes through.
    box.locked = false
    engine().syncNow()
    assertTrue(network.opens > opens)
    assertTrue(identity.syncedAt!! > syncedAt!!)
  }

  @Test
  fun a_listener_with_another_certificate_hears_nothing() = runBlocking<Unit> {
    val stranger = FakeListener(FakeListener.fingerprintOf("stranger"), Endpoint("192.0.2.20", 5281)).also(network::add)
    val real = invite()
    val spoofed = PairInvite(1, real.group, real.device, real.name, real.fingerprint, real.key, real.id, listOf(stranger.endpoint.address), stranger.endpoint.port, real.expires)
    val outcome = engine().pair(spoofed)
    assertEquals(PairOutcome.Problem(SyncWords.WRONG_PC), outcome)
    assertTrue(stranger.heard.isEmpty())
    assertEquals(0, stranger.handshakes.get())
    assertEquals(PairState.UNPAIRED, engine().pairState())
  }

  @Test
  fun a_used_code_and_a_code_that_ran_out_say_so() = runBlocking<Unit> {
    val code = invite()
    assertEquals(PairOutcome.Paired("Desk PC"), engine().pair(code))
    identity.forget()
    assertEquals(PairOutcome.Problem(SyncWords.USED), engine().pair(code))
    val late = invite()
    nowMs += 601_000
    assertEquals(PairOutcome.Problem(SyncWords.EXPIRED), engine().pair(late))
  }

  @Test
  fun nothing_answering_says_it_couldnt_reach_the_pc() = runBlocking<Unit> {
    val code = invite()
    listener.close()
    assertEquals(PairOutcome.Problem(SyncWords.UNREACHABLE), engine().pair(code))
  }

  @Test
  fun local_network_off_says_how_to_turn_it_on_and_stops_trying() = runBlocking<Unit> {
    val real = invite()
    val code = PairInvite(1, real.group, real.device, real.name, real.fingerprint, real.key, real.id, listOf("192.0.2.30", listener.endpoint.address), real.port, real.expires)
    network.localNetworkOff = true
    assertEquals(PairOutcome.Problem(SyncWords.LOCAL_NETWORK_OFF), engine().pair(code))
    // One refusal is enough: the other address and mDNS would only fail the same way.
    assertEquals(1, network.opens)
    assertEquals(0, finders.get())
    assertEquals(PairState.UNPAIRED, engine().pairState())
  }

  @Test
  fun a_typed_code_with_local_network_off_says_so() = runBlocking<Unit> {
    network.localNetworkOff = true
    assertEquals(PairOutcome.Problem(SyncWords.LOCAL_NETWORK_OFF), engine().pairTyped(TypedCode.parse("1WF2-TF2B-B9MQ-H1WP")!!))
    assertEquals(0, network.opens)
  }

  @Test
  fun a_paired_phone_with_local_network_off_says_so_not_just_not_near() = runBlocking<Unit> {
    pair()
    network.localNetworkOff = true
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertEquals("local_network", status.problem)
    assertEquals(SyncWords.LOCAL_NETWORK_OFF, SyncProblems.words("local_network", "Desk PC"))
    // Allowed again: the next sync goes through and the problem clears.
    network.localNetworkOff = false
    assertNull(engine().syncNow().problem)
  }

  @Test
  fun a_pairing_that_reached_no_pc_says_why() {
    assertEquals(SyncWords.WRONG_PC, SyncEngine.pairProblem(wrongPin = true, localNetworkDenied = true))
    assertEquals(SyncWords.LOCAL_NETWORK_OFF, SyncEngine.pairProblem(wrongPin = false, localNetworkDenied = true))
    assertEquals(SyncWords.UNREACHABLE, SyncEngine.pairProblem(wrongPin = false, localNetworkDenied = false))
  }

  @Test
  fun a_typed_code_finds_the_pc_learns_its_certificate_and_pairs() = runBlocking<Unit> {
    val code = TypedCode.parse("1WF2-TF2B-B9MQ-H1WP")!!
    val typed = PairCrypto.typed(code)
    listener.showCode(typed.id, typed.key, group = ByteArray(0))
    found = mapOf("t=${typed.find}" to listOf(listener.endpoint))
    val outcome = engine().pairTyped(code)
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertEquals(B64.encode(listener.group), identity.group)
    // The first connection only learned the certificate: the listener heard nothing on it.
    assertEquals("pair", (listener.heard.first()["type"] as JsonPrimitive).content)
  }

  @Test
  fun a_later_sync_uses_the_address_that_worked_and_takes_new_changes() = runBlocking<Unit> {
    pair()
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000002", "Made up thing 2", "1796742120000-0000-3f2a9c1b"))
    val before = network.opens
    val status = engine().syncNow()
    assertEquals(PairState.PAIRED, status.state)
    assertNull(status.problem)
    assertEquals(before + 1, network.opens)
    assertEquals(0, finders.get())
    assertTrue(store.merged.any { it.uid == "7a000000-0000-4000-8000-000000000002" })
  }

  @Test
  fun clocks_seven_minutes_apart_still_sync_with_a_note() = runBlocking<Unit> {
    pair()
    listener.nowMs = { nowMs + 7 * 60_000 }
    val status = engine().syncNow()
    assertEquals(7L, status.clockNote)
  }

  @Test
  fun a_removed_phone_forgets_its_key_and_says_so() = runBlocking<Unit> {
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
  fun a_pc_that_cant_be_reached_leaves_changes_waiting() = runBlocking<Unit> {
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
  fun off_wifi_and_off_vpn_no_home_address_is_tried() = runBlocking<Unit> {
    pair()
    val before = network.opens
    engine(NetworkReach(lan = false, vpn = false)).syncNow()
    assertEquals(before, network.opens)
    assertEquals(0, finders.get())
  }

  @Test
  fun a_key_that_cant_be_opened_here_asks_to_pair_again() = runBlocking<Unit> {
    pair()
    // The same file on another install: its key isn't there.
    identity = SyncIdentityFile(file, MemoryBox(install = 2))
    val status = engine().refresh()
    assertEquals(PairState.RESTORED, status.state)
    assertEquals(SyncWords.RESTORED, SyncProblems.words(status.problem!!, "Desk PC"))
    val before = network.opens
    engine().syncNow()
    assertEquals(before, network.opens)
  }

  @Test
  fun a_database_restored_without_its_identity_asks_to_pair_again() = runBlocking<Unit> {
    clockDevice = "77d0e1aa"
    assertEquals(PairState.RESTORED, engine().pairState())
  }

  @Test
  fun stop_syncing_tells_the_pc_and_forgets_the_key_but_keeps_the_data() = runBlocking<Unit> {
    pair()
    engine().stop()
    assertEquals(1, stopped)
    assertEquals(PairState.UNPAIRED, engine().pairState())
    assertTrue(listener.members.devices.single { it.kind == "phone" }.removed)
    // The change log stays on, and that doesn't read as a restore.
    assertNotNull(clockDevice)
    assertTrue(identity.exists)
  }

  @Test
  fun the_app_hears_of_pairing_and_stopping_once_the_status_says_so() = runBlocking<Unit> {
    // The app schedules its background syncs from the status, so it must already read paired (or unpaired) then.
    val heard = ArrayList<String>()
    lateinit var phone: SyncEngine
    phone = engine(onPaired = { heard += "paired ${phone.status.value.state}" }, onStopped = { heard += "stopped ${phone.status.value.state}" })
    assertTrue(phone.pair(invite()) is PairOutcome.Paired)
    phone.stop()
    assertEquals(listOf("paired PAIRED", "stopped UNPAIRED"), heard)
  }

  @Test
  fun a_removed_phone_tells_the_app_once_the_status_says_unpaired() = runBlocking<Unit> {
    pair()
    listener.members = listener.members.copy(devices = listener.members.devices.map { if (it.kind == "phone") it.copy(removed = true) else it })
    val heard = ArrayList<PairState>()
    lateinit var phone: SyncEngine
    phone = engine(onStopped = { heard += phone.status.value.state })
    phone.syncNow()
    assertEquals(listOf(PairState.UNPAIRED), heard)
  }

  @Test
  fun the_identity_file_reads_back_as_written() = runBlocking<Unit> {
    pair()
    val again = SyncIdentityFile(file, MemoryBox())
    assertEquals(identity.device, again.device)
    assertEquals(identity.peer, again.peer)
    assertEquals(identity.members, again.members)
    assertEquals(listener.endpoint, again.lastGood)
    assertTrue(again.deviceKey()!!.contentEquals(identity.deviceKey()!!))
    assertEquals(identity.cursor(listener.device), again.cursor(listener.device))
  }

  @Test
  fun the_sync_words_write_times_as_the_pc_does() {
    assertEquals("3:15 PM", SyncWords.time(kotlinx.datetime.LocalTime(15, 15)))
    assertEquals("12:05 AM", SyncWords.time(kotlinx.datetime.LocalTime(0, 5)))
    assertEquals("12:00 PM", SyncWords.time(kotlinx.datetime.LocalTime(12, 0)))
    assertEquals("9:41 AM", SyncWords.time(kotlinx.datetime.LocalTime(9, 41)))
  }
}
