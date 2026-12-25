package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.Hlc
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

/**
 * A phone whose clock was set 3 days ahead and then put right (docs/design/sync-design.md 2.8): the changes it made
 * meanwhile are stamped again to now, once, and then the PC takes them. The change log's triggers read SQLite's own
 * clock, so these tests run on the real time.
 */
class ClockAheadTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val day = 24L * 60 * 60 * 1000

  private suspend fun WaypointDatabase.item(uid: String, title: String) =
    exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', ?, 0, 0, ?, '')", title, uid)

  private fun stamps(r: SyncRecord): List<String> = listOfNotNull(r.born, r.gone) + r.groups.values.flatMap { listOfNotNull(it.stamp, it.base) }

  private fun title(r: SyncRecord) = (r.groups.getValue("text").value["title"] as JsonPrimitive).content

  @Test
  fun a_clock_put_right_stamps_the_changes_made_meanwhile_again_once() = SyncDbTesting.withDatabase { db ->
    val store = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { TimeZone.UTC })
    val real = Clock.System.now()
    db.item("7a000000-0000-4000-8000-000000000041", "Made up before")
    store.turnOn(real)
    val bornBefore = db.one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000041'")!!
    // A record from the PC, stamped by its clock, is left as it is.
    db.exec("INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('items', 'made-up-pc-row', ?, ?, NULL, 1, ?)", "1700000000000-0000-3f2a9c1b", "1700000060000-0000-3f2a9c1b", pc)

    // The phone's clock ran 3 days ahead: what it changed then carries its stamps.
    db.exec("UPDATE sync_clock SET wall = ?, counter = 0", real.toEpochMilliseconds() + 3 * day)
    db.item("7a000000-0000-4000-8000-000000000042", "Made up while ahead")
    db.exec("UPDATE items SET title = 'Made up before, changed' WHERE uid = '7a000000-0000-4000-8000-000000000041'")
    val sentFrom = db.one("SELECT max(seq) FROM sync_rows")!!.toLong()
    val ahead = store.readFeed(pc, SyncCursor(store.epoch(), 0), 100, 1_000_000).records
    assertTrue(ahead.flatMap(::stamps).any { Hlc.ahead(it, real.toEpochMilliseconds()) }, "Stamped days ahead")

    // The clock is right again: the next sync puts the clock row back and stamps them again.
    val now = Clock.System.now()
    assertTrue(store.fixClockAhead(now))
    assertTrue(db.one("SELECT wall FROM sync_clock")!!.toLong() - now.toEpochMilliseconds() < 60_000, "The clock row is back to now")
    val records = store.readFeed(pc, SyncCursor(store.epoch(), 0), 100, 1_000_000).records
    assertEquals(setOf("Made up before, changed", "Made up while ahead"), records.map(::title).toSet())
    assertTrue(records.flatMap(::stamps).none { Stamp.wallOf(it) > now.toEpochMilliseconds() + 60_000 }, "Nothing is stamped ahead any more")
    val changed = records.first { title(it) == "Made up before, changed" }
    assertEquals(bornBefore, changed.born, "A stamp from before the clock went wrong stays")
    assertTrue(changed.groups.getValue("text").stamp > bornBefore, "The change still stamps after its birth")
    assertEquals("1700000060000-0000-3f2a9c1b", db.one("SELECT hlc FROM sync_rows WHERE uid = 'made-up-pc-row'"), "The PC's stamps aren't touched")
    assertTrue(db.one("SELECT min(seq) FROM sync_rows WHERE via IS NULL AND uid LIKE '7a%04_'")!!.toLong() > sentFrom, "They're sent again, with new change numbers")

    // Once: the clock isn't ahead now, and a change made after stamps past the ones made again.
    assertFalse(store.fixClockAhead(Clock.System.now()))
    db.exec("UPDATE items SET title = 'Made up while ahead, changed' WHERE uid = '7a000000-0000-4000-8000-000000000042'")
    val newest = db.one("SELECT hlc FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000042'")!!
    assertTrue(records.flatMap(::stamps).all { it < newest })
  }

  /**
   * The phone's clock ran ahead while the PC had removed it, and it paired again since, which gives it a new device
   * id. What it stamped ahead carries the old id, and is still this phone's to stamp again: nothing a merge brought
   * can be more than a day ahead, since a merge refuses that.
   */
  @Test
  fun changes_stamped_ahead_before_pairing_again_are_stamped_again_too() = SyncDbTesting.withDatabase { db ->
    val real = Clock.System.now()
    RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { TimeZone.UTC }).turnOn(real)
    db.exec("UPDATE sync_clock SET wall = ?, counter = 0", real.toEpochMilliseconds() + 3 * day)
    db.item("7a000000-0000-4000-8000-000000000051", "Made up while ahead and removed")
    // A record the PC stamped a few minutes ahead of this phone, as a merge takes it.
    val pcStamp = "${real.toEpochMilliseconds() + 5 * 60_000}-0000-3f2a9c1b"
    db.exec("INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('items', 'made-up-pc-row', ?, ?, NULL, 1, ?)", pcStamp, pcStamp, pc)

    val again = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity("88e1f2bb3c4d5e6f8a70819203b4c5d6"), zone = { TimeZone.UTC })
    again.turnOn(real)
    assertEquals("88e1f2bb", again.clockDevice())
    val now = Clock.System.now()
    assertTrue(again.fixClockAhead(now))
    val records = again.readFeed(pc, SyncCursor(again.epoch(), 0), 100, 1_000_000).records
    assertEquals(listOf("Made up while ahead and removed"), records.map(::title))
    assertTrue(records.flatMap(::stamps).none { Hlc.ahead(it, now.toEpochMilliseconds()) }, "Nothing the PC would refuse is left: ${records.flatMap(::stamps)}")
    assertEquals(pcStamp, db.one("SELECT hlc FROM sync_rows WHERE uid = 'made-up-pc-row'"), "The PC's stamps aren't touched")
    assertTrue(db.one("SELECT wall FROM sync_clock")!!.toLong() - now.toEpochMilliseconds() < 10 * 60_000, "The clock row is back near now")
  }

  @Test
  fun a_pc_whose_feed_started_over_gets_back_what_it_had_sent() = SyncDbTesting.withDatabase { db ->
    val network = FakeNetwork()
    val listener = FakeListener(FakeListener.fingerprintOf("desk")).also(network::add)
    val identity = SyncIdentityFile(MemoryTextStorage(), MemoryBox())
    val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
    val engine =
      SyncEngine(
        identity = identity,
        data =
          object : SyncData {
            override val store = store

            override suspend fun turnOn(now: Instant) = store.turnOn(now)

            override suspend fun clockDevice() = store.clockDevice()
          },
        connector = network.connector,
        finder = { Finder { _, _, _ -> emptyList() } },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { Clock.System.now() },
        phoneName = { "Test phone" },
        app = "1.0",
        findMs = 100,
      )
    val stamp = "1700000060000-0000-3f2a9c1b"
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000061", "Made on the PC on Tuesday", stamp))
    listener.addToFeed(SyncRecord("items", "7a000000-0000-4000-8000-000000000062", stamp, "1700000070000-0000-3f2a9c1b", emptyMap()))
    assertTrue(engine.pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) is PairOutcome.Paired)
    assertEquals(null, engine.syncNow().problem)
    assertTrue(listener.merged.isEmpty(), "The PC isn't sent its own changes back")

    // The PC's database was damaged, and Monday's backup, without either, is in its place.
    listener.startOver("TW9uZGF5J3MgYmFja3Vw")
    assertEquals(null, engine.syncNow().problem)
    val back = listener.merged.associateBy { it.uid }
    assertEquals("Made on the PC on Tuesday", back["7a000000-0000-4000-8000-000000000061"]?.let(::title))
    assertEquals("1700000070000-0000-3f2a9c1b", back["7a000000-0000-4000-8000-000000000062"]?.gone, "What was deleted goes back as deleted")
    assertEquals(stamp, back.getValue("7a000000-0000-4000-8000-000000000061").born, "As the PC stamped it")

    listener.merged.clear()
    assertEquals(null, engine.syncNow().problem)
    assertTrue(listener.merged.isEmpty(), "Once")
  }

  @Test
  fun a_phone_whose_clock_was_ahead_syncs_once_it_is_right_and_says_so() = SyncDbTesting.withDatabase { db ->
    val network = FakeNetwork()
    val listener = FakeListener(FakeListener.fingerprintOf("desk")).also(network::add)
    val identity = SyncIdentityFile(MemoryTextStorage(), MemoryBox())
    val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
    var fix = true
    val engine =
      SyncEngine(
        identity = identity,
        data =
          object : SyncData {
            override val store = store

            override suspend fun turnOn(now: Instant) = store.turnOn(now)

            override suspend fun clockDevice() = store.clockDevice()

            override suspend fun fixClockAhead(now: Instant) = fix && store.fixClockAhead(now)
          },
        connector = network.connector,
        finder = { Finder { _, _, _ -> emptyList() } },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { Clock.System.now() },
        phoneName = { "Test phone" },
        app = "1.0",
        findMs = 100,
      )
    assertTrue(engine.pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) is PairOutcome.Paired)

    db.exec("UPDATE sync_clock SET wall = ?, counter = 0", Clock.System.now().toEpochMilliseconds() + 3 * day)
    db.item("7a000000-0000-4000-8000-000000000051", "Made up while ahead")

    // Without the fix, the PC refuses every change until real time catches up.
    fix = false
    assertEquals("clocks", engine.syncNow().problem)
    assertTrue(listener.merged.none { it.uid == "7a000000-0000-4000-8000-000000000051" })

    fix = true
    val status = engine.syncNow()
    assertEquals(SyncProblems.CLOCK_FIXED, status.problem)
    assertEquals(SyncWords.CLOCK_FIXED, SyncProblems.words(status.problem!!, "Desk PC"))
    assertEquals(listOf("Made up while ahead"), listener.merged.filter { it.uid == "7a000000-0000-4000-8000-000000000051" }.map(::title))

    // The next sync has nothing to say about the clock.
    assertEquals(null, engine.syncNow().problem)
  }
}
