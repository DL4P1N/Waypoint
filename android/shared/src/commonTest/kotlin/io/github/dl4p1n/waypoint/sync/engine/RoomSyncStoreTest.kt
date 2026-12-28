package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** RoomSyncStore on the shared database: turning sync on, the feed, applying a schedule to reminder rows, a restore, and what SQLite refuses. */
class RoomSyncStoreTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val now = Instant.parse("2026-12-08T16:05:00Z")
  private val identity = MemorySyncIdentity(phone)
  private val summaries = ArrayList<MergeSummary>()

  private fun store(db: WaypointDatabase, privateRows: PrivateRows = MemoryPrivateRows()) =
    RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC }, privateRows = privateRows) { summaries += it }

  private suspend fun WaypointDatabase.item(uid: String, title: String): Long {
    exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', ?, 0, 0, ?, '')", title, uid)
    return one("SELECT id FROM items WHERE uid = ?", uid)!!.toLong()
  }

  @Test
  fun turning_sync_on_logs_every_row_and_the_feed_pages_them() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    for (i in 1..3) db.item("7a000000-0000-4000-8000-00000000000$i", "Made up thing $i")
    assertFalse(store.isOn())
    store.turnOn(now)
    assertTrue(store.isOn())
    assertEquals("1", db.one("SELECT count(DISTINCT born) FROM sync_rows WHERE table_name = 'items'"), "Every row is born with one stamp")
    assertEquals("3", db.one("SELECT count(*) FROM sync_rows"))
    assertEquals("77d0e1aa", store.clockDevice())

    val first = store.readFeed(pc, SyncCursor("an old epoch", 9), maxRecords = 2, maxBytes = 1_000_000)
    assertTrue(first.reset, "An old epoch reads the feed from the start")
    assertEquals(2, first.records.size)
    assertTrue(first.more)
    val second = store.readFeed(pc, SyncCursor(store.epoch(), first.through), maxRecords = 2, maxBytes = 1_000_000)
    assertEquals(listOf("Made up thing 3"), second.records.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content })
    assertFalse(second.more)

    db.exec("UPDATE sync_rows SET via = ? WHERE uid = '7a000000-0000-4000-8000-000000000001'", pc)
    val again = store.readFeed(pc, SyncCursor(store.epoch(), 0), maxRecords = 10, maxBytes = 1_000_000)
    assertEquals(2, again.records.size, "A record the PC sent, unchanged since, isn't sent back to it")

    // A change made here after sync is on is logged, and the feed carries it.
    db.exec("UPDATE items SET title = 'Made up thing 3, changed' WHERE uid = '7a000000-0000-4000-8000-000000000003'")
    val changed = store.readFeed(pc, SyncCursor(store.epoch(), second.through), maxRecords = 10, maxBytes = 1_000_000)
    assertEquals(listOf("Made up thing 3, changed"), changed.records.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content })
    assertEquals("items" to "7a000000-0000-4000-8000-000000000003", store.itemRecord(db.one("SELECT id FROM items WHERE uid = '7a000000-0000-4000-8000-000000000003'")!!.toLong())!!.let { it.second.table to it.first })
  }

  @Test
  fun a_first_sync_cut_off_partway_goes_on_from_where_it_was_and_leaves_no_half_state() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val key = ByteArray(32) { it.toByte() }
    val listener = FakeListener(FakeListener.fingerprintOf("desk"))
    listener.nowMs = { now.toEpochMilliseconds() }
    listener.members = listener.members.copy(devices = listener.members.devices + Member(phone, "Test phone", "phone", io.github.dl4p1n.waypoint.sync.B64.encode(io.github.dl4p1n.waypoint.sync.PairCrypto.verifier(key)), emptyList(), emptyList(), null, false))
    fun uid(i: Int) = "7a000000-0000-4000-8000-0000000000${40 + i}"
    for (i in 1..7) listener.addToFeed(madeUpItem(uid(i), "Made up thing $i", "1796745960000-000$i-3f2a9c1b"))
    val client = SyncClient(store, { now }, "1.0", pageRecords = 2)
    fun pulls() = listener.heard.filter { (it["type"] as JsonPrimitive).content == "pull" }.map { (it["since"] as JsonPrimitive).content.toLong() }

    // The connection breaks in place of the third page.
    listener.cutAtPull = 3
    val first = client.sync(listener.session(), Credentials(phone, key), listener.device, 0)
    assertTrue(first is SessionResult.Failed, "$first")
    assertEquals(listOf(0L, 2L, 4L), pulls())
    assertEquals("0", db.one("SELECT count(*) FROM items"), "Nothing is merged before the last page")
    assertNull(store.cursorFor(listener.device))

    // Meanwhile the PC changes a thing the phone already has staged.
    listener.addToFeed(madeUpItem(uid(1), "Made up thing 1, changed", "1796745990000-0000-3f2a9c1b"))

    val second = client.sync(listener.session(), Credentials(phone, key), listener.device, 0)
    assertTrue(second is SessionResult.Synced, "$second")
    assertEquals(listOf(0L, 2L, 4L, 4L, 6L), pulls(), "The next sync goes on from the pages it kept")
    assertEquals("7", db.one("SELECT count(*) FROM items"))
    assertEquals("Made up thing 1, changed", db.one("SELECT title FROM items WHERE uid = ?", uid(1)))
    assertEquals(8L, store.cursorFor(listener.device)?.seq)
    assertTrue(store.lastTimings.endsWith("(0 twice)"), "Records with nothing left to find are written once: ${store.lastTimings}")

    // A session that broke off and whose pages no longer fit (the PC's feed started over) starts from the beginning.
    for (i in 8..12) listener.addToFeed(madeUpItem(uid(i), "Made up thing $i", "1796745995000-000${i - 8}-3f2a9c1b"))
    listener.cutAtPull = 8
    assertTrue(client.sync(listener.session(), Credentials(phone, key), listener.device, 0) is SessionResult.Failed)
    assertNotNull(store.stagedThrough(listener.device, store.cursorFor(listener.device), listener.epoch))
    assertNull(store.stagedThrough(listener.device, store.cursorFor(listener.device), "another epoch"))
    assertNull(store.stagedThrough(listener.device, store.cursorFor(listener.device), listener.epoch), "What didn't fit was dropped")
  }

  @Test
  fun a_paired_phone_that_began_again_empty_gets_everything_back_and_deletes_nothing() = SyncDbTesting.withDatabase { db ->
    val key = ByteArray(32) { it.toByte() }
    val listener = FakeListener(FakeListener.fingerprintOf("desk"))
    listener.nowMs = { now.toEpochMilliseconds() }
    listener.members = listener.members.copy(devices = listener.members.devices + Member(phone, "Test phone", "phone", io.github.dl4p1n.waypoint.sync.B64.encode(io.github.dl4p1n.waypoint.sync.PairCrypto.verifier(key)), emptyList(), emptyList(), null, false))
    val fromThePc = "7a000000-0000-4000-8000-000000000061"
    val fromThePhone = "7a000000-0000-4000-8000-000000000062"
    listener.addToFeed(madeUpItem(fromThePc, "Made up PC errand", "1796745960000-0001-3f2a9c1b"))

    // The phone as it was: an errand of its own, synced. The PC has both, and knows which one the phone sent it.
    val store = store(db)
    db.item(fromThePhone, "Made up phone errand")
    store.turnOn(now)
    assertTrue(SyncClient(store, { now }, "1.0").sync(listener.session(), Credentials(phone, key), listener.device, 0) is SessionResult.Synced)
    listener.addToFeed(listener.merged.single { it.uid == fromThePhone }, via = phone)
    listener.merged.clear()
    assertNotNull(identity.cursor(listener.device))

    // Its data was damaged, so Android deleted it and the app went on with an empty database, still paired.
    SyncDbTesting.withDatabase { empty ->
      val again = store(empty)
      assertFalse(again.isOn())
      // What SyncEngine does before a paired phone's sync when its database has no change log.
      again.turnOn(now)
      assertNull(identity.cursor(listener.device), "Nothing of the PC's feed is in this database, whatever was merged into the last one")

      val result = SyncClient(again, { now }, "1.0").sync(listener.session(), Credentials(phone, key), listener.device, 0)
      assertTrue(result is SessionResult.Synced, "$result")
      assertEquals(listOf("Made up PC errand", "Made up phone errand"), empty.write { it.rows("SELECT title FROM items ORDER BY title").map { r -> r["title"] as String } })
      assertEquals(emptyList(), listener.merged.toList(), "It has nothing to send, least of all a delete")
    }
  }

  @Test
  fun the_pcs_feed_is_read_again_once_after_an_update_that_syncs_more_settings() = SyncDbTesting.withDatabase { db ->
    val file = MemoryTextStorage("""{"device":"$phone"}""")
    fun store() = RoomSyncStore(db, VectorSchema.schema, SyncIdentityFile(file, MemoryBox()), zone = { TimeZone.UTC })
    store().turnOn(now)
    // As a version before the newest synced settings left it: it refused those rows, and its cursor moved past them.
    file.write("""{"device":"$phone","cursors":{"$pc":{"epoch":"pc-epoch","seq":42}}}""")
    assertEquals(SyncCursor("pc-epoch", 0), store().cursorFor(pc))

    store().mergeStaged(pc, SyncCursor("pc-epoch", 43), now)
    assertEquals(SyncCursor("pc-epoch", 43), store().cursorFor(pc))
  }

  @Test
  fun a_table_only_a_newer_pc_has_doesnt_stop_the_sync_and_is_read_after_the_update() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val stamp = "1796745600000-0000-3f2a9c1b"
    val later = SyncRecord("made_up_later", "7a000000-0000-4000-8000-0000000000a1", stamp, null, mapOf("what" to SyncGroup(stamp, null, JsonObject(mapOf("what" to JsonPrimitive("made up"))))))
    store.stage(pc, listOf(later, later.copy(uid = "7a000000-0000-4000-8000-0000000000a2", gone = stamp), madeUpItem("7a000000-0000-4000-8000-0000000000a3", "Made up errand", stamp)))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 7), now).refused)
    assertEquals("Made up errand", db.one("SELECT title FROM items"), "The rest of the sync lands")
    assertEquals(SyncCursor("pc-epoch", 7), store.cursorFor(pc))

    // An update that knows one more table finds a cursor kept without it, and reads the PC's feed from the start.
    identity.setCursor(pc, SyncCursor("pc-epoch", 7), VectorSchema.schema.takesIn.substringBeforeLast(','))
    assertEquals(SyncCursor("pc-epoch", 0), store.cursorFor(pc))
  }

  @Test
  fun the_local_change_number_moves_for_changes_here_and_not_for_what_a_merge_wrote() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    db.item("7a000000-0000-4000-8000-000000000031", "Made up thing here")
    store.turnOn(now)
    val start = store.localChangeSeq()
    assertTrue(start > 0)
    store.stage(pc, listOf(madeUpItem("7a000000-0000-4000-8000-000000000032", "Made up thing from the PC", "1796745960000-0000-3f2a9c1b")))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)
    assertEquals("1", db.one("SELECT count(*) FROM items WHERE uid = '7a000000-0000-4000-8000-000000000032'"))
    assertEquals(start, store.localChangeSeq(), "What sync merged in isn't a change to send")
    db.exec("UPDATE items SET title = 'Made up thing here, changed' WHERE uid = '7a000000-0000-4000-8000-000000000031'")
    assertTrue(store.localChangeSeq() > start, "An edit here is")
  }

  @Test
  fun a_merged_schedule_rewrites_the_reminders_and_keeps_a_card_that_came_back() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    val uid = "7a000000-0000-4000-8000-000000000010"
    val id = db.item(uid, "Made up errand")
    db.exec("INSERT INTO reminders (item_id, remind_at, follow_up, came_back, uid, changed_at) VALUES ($id, '2026-12-08T09:00:00', 0, 0, '', '')")
    db.exec("INSERT INTO reminders (item_id, remind_at, follow_up, came_back, uid, changed_at) VALUES ($id, '2026-12-08T08:30:00', 0, 1, '', '')")
    store.turnOn(now)
    val mine = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.single()
    val stamp = "1796745960000-0000-3f2a9c1b"
    val schedule =
      JsonObject(
        mapOf(
          "due_date" to JsonPrimitive("2026-12-09"),
          "reminders" to JsonArray(listOf(JsonObject(mapOf("at" to JsonPrimitive("2026-12-09T09:00:00"), "message" to JsonPrimitive("Made up note"), "follow_up" to JsonPrimitive(false))))),
        )
      )
    val close = JsonObject(mapOf("done" to JsonPrimitive(true), "done_at" to JsonPrimitive("2026-12-08T10:05:00"), "canceled" to JsonPrimitive(false)))
    val incoming = mine.copy(groups = mine.groups + ("schedule" to SyncGroup(stamp, mine.born, schedule)) + ("close" to SyncGroup(stamp, mine.born, close)))
    store.stage(pc, listOf(incoming))
    val result = store.mergeStaged(pc, SyncCursor("pc-epoch", 4), now)
    assertNull(result.refused)
    assertEquals(listOf("items/$uid"), result.written)
    assertEquals("2026-12-09", db.one("SELECT due_date FROM items WHERE id = $id"))
    assertEquals("2026-12-08T16:06:00.000Z", db.one("SELECT changed_at FROM items WHERE id = $id"), "changed_at is the newest stamp's time")
    assertEquals("2026-12-09T09:00:00|Made up note", db.one("SELECT remind_at || '|' || message FROM reminders WHERE item_id = $id AND came_back = 0"))
    assertEquals("1", db.one("SELECT count(*) FROM reminders WHERE item_id = $id AND came_back = 0"))
    assertEquals("2026-12-08T08:30:00", db.one("SELECT remind_at FROM reminders WHERE item_id = $id AND came_back = 1"), "The card that came back is this phone's own")
    assertEquals(SyncCursor("pc-epoch", 4), store.cursorFor(pc))
    assertEquals(listOf(id), summaries.single().itemsClosed, "The app is told which items are done now")
    assertEquals(stamp, db.one("SELECT stamp FROM sync_fields WHERE uid = '$uid' AND grp = 'schedule'"), "Nothing it applied was logged as this phone's change")
  }

  @Test
  fun a_deleted_item_with_a_long_history_goes_in_pages_the_pc_takes() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    val uid = "7a000000-0000-4000-8000-000000000081"
    val id = db.item(uid, "Made up habit")
    for (n in 1..5) {
      db.exec("INSERT INTO item_history (happened_at, action, item_id, kind, title, hidden, uid, changed_at) VALUES ('2026-12-0${n}T10:00:00', 'Done', ?, 'Task', 'Made up habit', 0, ?, '')", id, "7a000000-0000-4000-8000-00000000009$n")
    }
    store.turnOn(now)
    db.exec("UPDATE sync_rows SET via = ?", pc)
    // Delete on To do: the item and its History go as deleted under one change number.
    db.exec("UPDATE items SET canceled = 1 WHERE uid = ?", uid)
    assertEquals("1", db.one("SELECT count(DISTINCT seq) FROM sync_rows WHERE gone IS NOT NULL"))

    // The PC takes at most so many records a page, and drops the session for more.
    val sent = ArrayList<String>()
    var page = store.readFeed(pc, SyncCursor(store.epoch(), 0), maxRecords = 2, maxBytes = 1_000_000)
    var pages = 1
    while (true) {
      assertTrue(page.records.size <= 2, "A page of ${page.records.size} records")
      sent += page.records.map { it.uid }
      if (!page.more) break
      page = store.readFeed(pc, SyncCursor(store.epoch(), page.through), maxRecords = 2, maxBytes = 1_000_000, after = page.after)
      pages++
    }
    assertEquals(3, pages)
    assertEquals(6, sent.toSet().size, "Each record is sent once")
    assertEquals(6, sent.size)
    assertEquals(db.one("SELECT max(seq) FROM sync_rows")!!.toLong(), page.through, "The last page ends on the change number")
  }

  @Test
  fun a_record_too_big_for_a_message_doesnt_hold_back_the_rest() = SyncDbTesting.withDatabase { db ->
    val logged = ArrayList<String>()
    val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC }, log = { logged += it }) {}
    val big = "7a000000-0000-4000-8000-0000000000a1"
    val small = "7a000000-0000-4000-8000-0000000000a2"
    store.turnOn(now)
    db.exec("INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES ('Made up archive', ?, '2026-12-08T09:00:00', ?, '')", "a".repeat(9_000_000), big)
    db.item(small, "Made up errand")

    val page = store.readFeed(pc, SyncCursor(store.epoch(), 0), maxRecords = 500, maxBytes = 1_000_000)
    assertEquals(listOf(small), page.records.map { it.uid }, "A note of 9 MB can't go in a message of 8, and the errand after it still goes")
    assertFalse(page.more)
    assertTrue(logged.any { "too big" in it }, "It says so in the log: $logged")

    // Made smaller, it goes like any other change.
    db.exec("UPDATE notes SET body = 'Short now' WHERE uid = ?", big)
    val later = store.readFeed(pc, SyncCursor(store.epoch(), page.through), maxRecords = 500, maxBytes = 1_000_000)
    assertEquals(listOf(big), later.records.map { it.uid })
  }

  @Test
  fun a_phone_with_no_cursor_for_the_pc_offers_back_what_the_pc_sent() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val key = ByteArray(32) { it.toByte() }
    val listener = FakeListener(FakeListener.fingerprintOf("desk"))
    listener.nowMs = { now.toEpochMilliseconds() }
    listener.members = listener.members.copy(devices = listener.members.devices + Member(phone, "Test phone", "phone", io.github.dl4p1n.waypoint.sync.B64.encode(io.github.dl4p1n.waypoint.sync.PairCrypto.verifier(key)), emptyList(), emptyList(), null, false))
    val uid = "7a000000-0000-4000-8000-000000000031"
    listener.addToFeed(madeUpItem(uid, "Made up thing from the PC", "1796745960000-0001-3f2a9c1b"))
    val client = SyncClient(store, { now }, "1.0")
    assertTrue(client.sync(listener.session(), Credentials(phone, key), listener.device, 0) is SessionResult.Synced)
    assertEquals(listener.device, db.one("SELECT via FROM sync_rows WHERE uid = ?", uid))
    assertTrue(client.sync(listener.session(), Credentials(phone, key), listener.device, 0) is SessionResult.Synced)
    assertEquals(emptyList(), listener.merged.map { it.uid }, "What the PC sent isn't sent back to it")

    // Stop syncing, then a new pairing: another id, a new epoch, and no cursor. The PC may have restored a backup in
    // between and no longer have what it sent, and this phone can't tell, so that goes back to it.
    val paired = "88e1f2bb2b3c4d5e8f60718293a4b5c6"
    listener.members = listener.members.copy(devices = listener.members.devices + Member(paired, "Test phone", "phone", io.github.dl4p1n.waypoint.sync.B64.encode(io.github.dl4p1n.waypoint.sync.PairCrypto.verifier(key)), emptyList(), emptyList(), null, false))
    val again = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(paired), zone = { TimeZone.UTC }) {}
    again.turnOn(now)
    assertNull(again.cursorFor(listener.device))
    assertTrue(SyncClient(again, { now }, "1.0").sync(listener.session(), Credentials(paired, key), listener.device, 0) is SessionResult.Synced)
    assertEquals(listOf(uid), listener.merged.map { it.uid })
  }

  @Test
  fun a_restore_puts_the_backup_back_on_every_device() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    db.item("7a000000-0000-4000-8000-000000000021", "Kept in the backup")
    store.turnOn(now)
    db.item("7a000000-0000-4000-8000-000000000022", "Made after the backup")
    val epoch = store.epoch()
    val bornBefore = db.one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'")!!
    // The backup was made before the second item, and before sync was on: its tables go in as they were.
    db.write { sql ->
      val before = SyncRestore.before(sql, phone)
      SyncTriggers.drop(sql)
      for (table in listOf("sync_clock", "sync_rows", "sync_fields", "sync_held")) sql.exec("DELETE FROM `$table`")
      sql.exec("DELETE FROM items WHERE uid = '7a000000-0000-4000-8000-000000000022'")
      SyncRestore.after(sql, VectorSchema.schema, before, now.toEpochMilliseconds() + 60_000)
    }
    assertNotEquals(epoch, store.epoch(), "A restore makes a new epoch, so peers read the feed again")
    assertEquals("77d0e1aa", store.clockDevice(), "It keeps this phone's id")
    val born = db.one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'")!!
    assertTrue(born > bornBefore, "What the backup holds is stamped again, so it wins everywhere")
    assertNull(db.one("SELECT gone FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'"))
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000022'"), "What it doesn't hold isn't sent as deleted: the change log forgets it")
    assertEquals("0", db.one("SELECT applying FROM sync_clock"))
    assertNotNull(db.one("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_log_items_%'"), "The change log's triggers are back")
  }

  /** A backup file's rows and sync tables, copied out and put back in the order a restore uses. */
  private suspend fun WaypointDatabase.copyOut() = write { sql -> (Sync.BOOKKEEPING + "items").associateWith { sql.rows("SELECT * FROM `$it`") } }

  private suspend fun WaypointDatabase.restore(copy: Map<String, List<Map<String, Any?>>>, at: Instant, device: String? = phone) = write { sql ->
    val before = SyncRestore.before(sql, device)
    assertNull(sql.rows("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_log_%'").firstOrNull(), "The rows that go and come in aren't logged as changes made here")
    for ((table, rows) in copy) {
      sql.exec("DELETE FROM `$table`")
      for (row in rows) sql.exec("INSERT INTO `$table` (${row.keys.joinToString()}) VALUES (${row.keys.joinToString { "?" }})", *row.values.toTypedArray())
    }
    SyncRestore.after(sql, VectorSchema.schema, before, at.toEpochMilliseconds())
  }

  /** The time by this phone's sync clock, which is where the stamps of what it changed are. */
  private suspend fun WaypointDatabase.clockNow() = Instant.fromEpochMilliseconds(one("SELECT wall FROM sync_clock")!!.toLong())

  @Test
  fun a_backup_restored_before_pairing_doesnt_beat_newer_changes_elsewhere() {
    val ticked = "7a000000-0000-4000-8000-000000000041"
    val untouched = "7a000000-0000-4000-8000-000000000042"
    val deleted = "7a000000-0000-4000-8000-000000000043"
    var copy = emptyMap<String, List<Map<String, Any?>>>()
    var monday = ""
    // Another phone synced with the PC, and backed up on Monday.
    SyncDbTesting.withDatabase { db ->
      for (uid in listOf(ticked, untouched, deleted)) db.item(uid, "Made up thing")
      store(db).turnOn(now)
      db.exec("UPDATE sync_rows SET via = ?", pc)
      copy = db.copyOut()
      monday = db.one("SELECT born FROM sync_rows WHERE uid = ?", ticked)!!
    }
    if (copy.isEmpty()) return
    SyncDbTesting.withDatabase { db ->
      // This phone never paired. It has a thing of its own.
      db.item("7a000000-0000-4000-8000-000000000049", "Only here")
      db.restore(copy, now + 4.days)
      val store = store(db)
      assertNotEquals("77d0e1aa", store.clockDevice(), "What changes here isn't stamped as the other phone's")
      db.exec("UPDATE items SET title = 'Changed here before pairing' WHERE uid = ?", untouched)
      store.turnOn(now + 5.days)
      assertEquals("77d0e1aa", store.clockDevice())
      assertEquals(monday, db.one("SELECT hlc FROM sync_rows WHERE uid = ?", ticked), "Pairing doesn't make Monday's rows new")

      val sent = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.associateBy { it.uid }
      assertEquals(setOf(ticked, untouched, deleted), sent.keys, "The PC is offered everything")
      val wednesday = "${(now + 2.days).toEpochMilliseconds()}-0000-3f2a9c1b"
      val done = JsonObject(mapOf("done" to JsonPrimitive(true), "done_at" to JsonPrimitive("2026-12-10T10:05:00"), "canceled" to JsonPrimitive(false)))
      val fromPc = sent.getValue(ticked).let { it.copy(groups = it.groups + ("close" to SyncGroup(wednesday, monday, done))) }
      store.stage(pc, listOf(fromPc, SyncRecord("items", deleted, monday, wednesday, emptyMap())))
      assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 4), now + 5.days).refused)
      assertEquals("1", db.one("SELECT done FROM items WHERE uid = ?", ticked), "Done on Wednesday stays done")
      assertEquals("0", db.one("SELECT count(*) FROM items WHERE uid = ?", deleted), "Deleted on Wednesday stays deleted")
      assertEquals("Changed here before pairing", db.one("SELECT title FROM items WHERE uid = ?", untouched))
    }
    SyncDbTesting.withDatabase { db ->
      // Switching back to this phone's own copy before pairing leaves no deletes behind for the PC.
      db.item("7a000000-0000-4000-8000-000000000049", "Only here")
      val own = db.copyOut()
      db.restore(copy, now + 4.days)
      db.restore(own, now + 4.days)
      val store = store(db)
      store.turnOn(now + 5.days)
      val sent = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records
      assertEquals(listOf("7a000000-0000-4000-8000-000000000049" to null), sent.map { it.uid to it.gone })
    }
    SyncDbTesting.withDatabase { db ->
      // Restored twice, it still has Monday's stamps.
      db.restore(copy, now + 4.days)
      db.restore(copy, now + 4.days)
      store(db).turnOn(now + 5.days)
      assertEquals(monday, db.one("SELECT max(hlc) FROM sync_rows"))
      assertEquals("3", db.one("SELECT count(*) FROM sync_rows WHERE gone IS NULL"))
    }
  }

  @Test
  fun a_note_the_pc_deleted_goes_from_the_phone_and_undo_brings_it_back() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val uid = "7a000000-0000-4000-8000-000000000045"
    val born = "1796745960000-0000-3f2a9c1b"
    fun group(stamp: String, vararg values: Pair<String, JsonPrimitive>) = SyncGroup(stamp, null, JsonObject(mapOf(*values)))
    fun close(stamp: String, canceled: Boolean) = group(stamp, "done" to JsonPrimitive(canceled), "canceled" to JsonPrimitive(canceled))
    val note =
      SyncRecord(
        "items",
        uid,
        born,
        null,
        mapOf(
          "kind" to group(born, "kind" to JsonPrimitive("Note")),
          "text" to group(born, "title" to JsonPrimitive("Made up note"), "body" to JsonPrimitive("Made up words")),
          "made" to group(born, "created_at" to JsonPrimitive("2026-12-08T15:00:00.000Z")),
          "close" to close(born, false),
        ),
      )
    var seq = 0L
    suspend fun take(record: SyncRecord?) {
      store.stage(pc, listOfNotNull(record))
      assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", ++seq), now).refused)
    }
    val deletedAt = "1796745970000-0000-3f2a9c1b"
    val deleted = note.copy(groups = note.groups + ("close" to close(deletedAt, true)))
    take(note)
    assertEquals("Made up note", db.one("SELECT title FROM notes"))
    take(deleted)
    assertEquals("0", db.one("SELECT count(*) FROM notes"), "Deleted on the PC, it goes from the phone")
    take(note.copy(groups = note.groups + ("close" to close("1796745980000-0000-3f2a9c1b", false))))
    assertEquals("Made up note|Made up words", db.one("SELECT title || '|' || body FROM notes"), "Undo on the PC brings it back")

    // An older version of the app put a deleted note in the phone's notes: the first merge after the update, which
    // reads every record once, takes it out.
    db.write { sql ->
      sql.exec("UPDATE sync_clock SET applying = 1")
      PhoneCodec(VectorSchema.schema, TimeZone.UTC, SqlitePhoneDb(sql), "77d0e1aa").write(deleted, 9, pc, shown = true)
      sql.exec("UPDATE sync_clock SET applying = 0")
    }
    assertEquals("1", db.one("SELECT count(*) FROM notes"))
    take(null)
    assertEquals("1", db.one("SELECT count(*) FROM notes"), "A later merge that brings nothing reads nothing")
    val updated = store(db)
    updated.stage(pc, emptyList())
    assertNull(updated.mergeStaged(pc, SyncCursor("pc-epoch", ++seq), now).refused)
    assertEquals(true, updated.lastRead.second)
    assertEquals("0", db.one("SELECT count(*) FROM notes"))
    assertEquals("1", db.one("SELECT count(*) FROM sync_rows WHERE uid = ? AND gone IS NULL", uid), "It isn't sent as deleted, so the PC's Undo still works")
  }

  @Test
  fun a_backup_restored_after_stop_syncing_doesnt_beat_newer_changes_on_the_pc() = SyncDbTesting.withDatabase { db ->
    val renamed = "7a000000-0000-4000-8000-000000000051"
    val added = "7a000000-0000-4000-8000-000000000052"
    db.item(renamed, "Pay rent")
    store(db).turnOn(now)
    db.exec("UPDATE sync_rows SET via = ?", pc)
    val copy = db.copyOut()
    val backedUp = db.one("SELECT hlc FROM sync_rows WHERE uid = ?", renamed)!!
    // Since the backup it was renamed and another was added, and both reached the PC.
    db.exec("UPDATE items SET title = 'Rent paid' WHERE uid = ?", renamed)
    db.item(added, "Made after the backup")
    db.exec("UPDATE sync_rows SET via = ?", pc)

    // Stop syncing forgets the pairing and leaves the change log. Then the backup is restored, and the phone pairs
    // again, which gives it a new id.
    db.restore(copy, now + 4.days, device = null)
    val again = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity("88e1f2bb2b3c4d5e8f60718293a4b5c6"), zone = { TimeZone.UTC }) {}
    again.turnOn(now + 5.days)

    val sent = again.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records
    assertEquals(listOf(renamed to null), sent.map { it.uid to it.gone }, "What the backup doesn't hold isn't deleted on the PC")
    assertEquals(backedUp, sent.single().groups.getValue("text").stamp, "The old title keeps its old stamp, so the PC's newer one wins")
  }

  @Test
  fun what_was_deleted_before_a_restore_stays_deleted() = SyncDbTesting.withDatabase { db ->
    val kept = "7a000000-0000-4000-8000-000000000061"
    val deleted = "7a000000-0000-4000-8000-000000000062"
    val store = store(db)
    db.item(kept, "In the backup")
    store.turnOn(now)
    val copy = db.copyOut()
    // Made after the backup and synced, then deleted here while the PC couldn't be reached.
    db.item(deleted, "Made after the backup")
    db.exec("DELETE FROM items WHERE uid = ?", deleted)
    val gone = db.one("SELECT gone FROM sync_rows WHERE uid = ?", deleted)
    assertNotNull(gone)

    db.restore(copy, now + 1.days)

    // The backup knows nothing of it, and the PC still has it: its delete is still on its way there.
    assertEquals(gone, db.one("SELECT gone FROM sync_rows WHERE uid = ?", deleted))
    val sent = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.associate { it.uid to it.gone }
    assertEquals(mapOf(kept to null, deleted to gone), sent)
  }

  @Test
  fun a_restore_takes_nothing_off_the_pc_and_what_the_backup_lacks_comes_back_from_it() = SyncDbTesting.withDatabase { db ->
    val own = "7a000000-0000-4000-8000-000000000081"
    val fromPc = "7a000000-0000-4000-8000-000000000082"
    val madeSince = "7a000000-0000-4000-8000-000000000083"
    val store = store(db)
    db.item(own, "On the phone before it paired")
    // The phone's own copy from before it paired: there's no change log in it.
    val copy = db.copyOut()
    store.turnOn(now)
    val pcs = madeUpItem(fromPc, "Only the PC ever had it", "1796745960000-0000-3f2a9c1b")
    store.stage(pc, listOf(pcs))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)
    db.item(madeSince, "Made here since the backup")
    // What the PC has of this phone's by now.
    val reached = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.single { it.uid == madeSince }

    // Restored, and then once more straight after.
    for (time in 1..2) {
      db.restore(copy, now + time.days)
      assertEquals(own, db.one("SELECT group_concat(uid) FROM items"), "Until the next sync the phone shows what the backup holds")
      assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid IN (?, ?)", fromPc, madeSince), "The change log forgets what the backup lacks")
      val sent = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records
      assertEquals(listOf(own to null), sent.map { it.uid to it.gone }, "Nothing is sent as deleted")
    }

    // The PC still has both, and sends them at the next sync.
    store.stage(pc, listOf(pcs, reached))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 3), db.clockNow()).refused)
    assertEquals("Made here since the backup,On the phone before it paired,Only the PC ever had it", db.one("SELECT group_concat(title) FROM (SELECT title FROM items WHERE canceled = 0 ORDER BY title)"))
  }

  @Test
  fun switching_back_after_a_restore_makes_no_delete_either() = SyncDbTesting.withDatabase { db ->
    val kept = "7a000000-0000-4000-8000-000000000085"
    val since = "7a000000-0000-4000-8000-000000000086"
    val dropped = "7a000000-0000-4000-8000-000000000087"
    val store = store(db)
    db.item(kept, "In the backup")
    db.item(dropped, "In the backup, deleted since")
    store.turnOn(now)
    val copy = db.copyOut()
    db.item(since, "Made since the backup")
    db.exec("DELETE FROM items WHERE uid = ?", dropped)
    val deletedAt = db.one("SELECT gone FROM sync_rows WHERE uid = ?", dropped)
    // The copy saved just before a restore, which Switch back puts back.
    val saved = db.copyOut()

    db.restore(copy, now + 1.days)
    assertEquals(mapOf(kept to null, dropped to null), store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.associate { it.uid to it.gone }, "What the backup holds is back, deleted since or not")

    db.restore(saved, now + 2.days)
    // The saved copy's own delete keeps the stamp it had. Had the PC synced in between, its copy would be newer and stay.
    assertEquals(mapOf(kept to null, since to null, dropped to deletedAt), store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.associate { it.uid to it.gone })
  }

  @Test
  fun a_delete_newer_than_the_one_the_backup_knows_stays_a_delete() = SyncDbTesting.withDatabase { db ->
    val uid = "7a000000-0000-4000-8000-000000000091"
    val store = store(db)
    store.turnOn(now)
    db.item(uid, "Deleted, brought back, deleted again")
    db.exec("DELETE FROM items WHERE uid = ?", uid)
    val first = db.one("SELECT gone FROM sync_rows WHERE uid = ?", uid)!!
    val copy = db.copyOut()
    db.item(uid, "Deleted, brought back, deleted again")
    db.exec("DELETE FROM items WHERE uid = ?", uid)
    val second = db.one("SELECT gone FROM sync_rows WHERE uid = ?", uid)!!
    assertTrue(second > first)

    db.restore(copy, now + 1.days)

    // The PC may have the copy that was brought back, which the backup's older delete wouldn't take off it.
    assertEquals(second, db.one("SELECT gone FROM sync_rows WHERE uid = ?", uid))
  }

  @Test
  fun what_the_backup_holds_as_deleted_here_and_came_back_since_is_not_deleted_again() = SyncDbTesting.withDatabase { db ->
    val logged = "7a000000-0000-4000-8000-000000000095"
    val unlogged = "7a000000-0000-4000-8000-000000000096"
    val store = store(db)
    db.item(logged, "Deleted, backed up, brought back")
    db.item(unlogged, "Deleted before sync was on, brought back")
    db.exec("UPDATE items SET canceled = 1 WHERE uid = ?", unlogged)
    // A copy from before sync was on, which holds one of them as deleted on this phone.
    val early = db.copyOut()
    store.turnOn(now)
    val turnedOn = db.one("SELECT gone FROM sync_rows WHERE uid = ?", unlogged)!!
    db.exec("UPDATE items SET canceled = 1 WHERE uid = ?", logged)
    val deletedAt = db.one("SELECT gone FROM sync_rows WHERE uid = ?", logged)!!
    // A copy that holds both so, one in its change log.
    val copy = db.copyOut()
    // Undo, for both, and the PC has them again.
    db.exec("UPDATE items SET canceled = 0")
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE gone IS NOT NULL"))
    val reached = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records

    db.restore(copy, now + 1.days)
    assertEquals("0", db.one("SELECT count(*) FROM items WHERE canceled = 0"), "Until the next sync the phone shows what the backup holds")
    assertEquals(deletedAt, db.one("SELECT gone FROM sync_rows WHERE uid = ?", logged), "The delete keeps the stamp it had, so bringing it back since is the newer change")
    assertEquals(turnedOn, db.one("SELECT gone FROM sync_rows WHERE uid = ?", unlogged))
    store.stage(pc, reached)
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 3), db.clockNow()).refused)
    assertEquals("2", db.one("SELECT count(*) FROM items WHERE canceled = 0"), "Both come back from the PC")

    db.restore(early, now + 2.days)
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid = ?", unlogged), "No delete is made for one the backup's change log doesn't know")
    assertEquals(0, store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.count { it.gone != null })
    store.stage(pc, reached)
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 5), db.clockNow()).refused)
    assertEquals("0", db.one("SELECT canceled FROM items WHERE uid = ?", unlogged), "It comes back from the PC")
  }

  @Test
  fun a_restore_deletes_neither_what_the_pc_canceled_nor_its_bank_profiles() = SyncDbTesting.withDatabase { db ->
    val kept = MemoryPrivateRows()
    val store = store(db, kept)
    val here = "7a000000-0000-4000-8000-000000000071"
    val onPc = "7a000000-0000-4000-8000-000000000072"
    db.item(here, "Deleted on this phone")
    db.item(onPc, "Canceled on the PC")
    store.turnOn(now)
    db.exec("UPDATE items SET canceled = 1 WHERE uid = ?", here)
    db.exec("UPDATE sync_clock SET applying = 1")
    db.exec("UPDATE items SET done = 1, canceled = 1 WHERE uid = ?", onPc)
    db.exec("INSERT INTO item_history (happened_at, action, item_id, kind, title, hidden, uid, changed_at) SELECT '2026-12-08T10:00:00', 'Canceled', id, 'Task', title, 0, uid || 'h', '' FROM items WHERE uid = ?", onPc)
    db.exec("INSERT INTO sync_rows (table_name, uid, born, hlc, seq) VALUES ('item_history', ? || 'h', '1700000060000-0000-3f2a9c1b', '1700000060000-0000-3f2a9c1b', 90)", onPc)
    db.exec("UPDATE sync_clock SET applying = 0")
    val stamp = "1796745960000-0000-3f2a9c1b"
    store.stage(pc, listOf(SyncRecord("preferences", "pref:bank_profiles", stamp, null, mapOf("value" to SyncGroup(stamp, null, JsonObject(mapOf("value" to JsonPrimitive("{}"))))))))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)

    val gone = { uid: String -> "SELECT gone FROM sync_rows WHERE uid = '$uid'" }
    val deletedAt = db.one(gone(here))
    assertNotNull(deletedAt)
    // A backup with everything in it, made just now, is restored.
    db.write { sql -> SyncRestore.after(sql, VectorSchema.schema, SyncRestore.before(sql, phone), now.toEpochMilliseconds() + 60_000) }
    assertEquals(deletedAt, db.one(gone(here)), "What was deleted on this phone goes as deleted, when it was and not now")
    assertNull(db.one(gone(onPc)), "What the PC only canceled stays in its History")
    assertNull(db.one(gone(onPc + "h")))
    assertNull(db.one(gone("pref:bank_profiles")), "The bank profiles aren't in a backup, so it says nothing about them")
    assertEquals(stamp, db.one("SELECT hlc FROM sync_rows WHERE uid = 'pref:bank_profiles'"))

    // One from before the PC sent them: they come again with the PC's feed, and aren't deleted anywhere.
    db.write { sql ->
      val before = SyncRestore.before(sql, phone)
      sql.exec("DELETE FROM sync_rows WHERE uid = 'pref:bank_profiles'")
      SyncRestore.after(sql, VectorSchema.schema, before, now.toEpochMilliseconds() + 120_000)
    }
    assertNull(db.one(gone("pref:bank_profiles")))
  }

  @Test
  fun the_pcs_bank_profiles_stay_out_of_the_database() = SyncDbTesting.withDatabase { db ->
    val kept = MemoryPrivateRows()
    val privateStore = store(db, kept)
    privateStore.turnOn(now)
    val text = """{ "checking": { "name": "Northwind Bank checking" }, "brokerage": { "name": "Fabrikam" } }"""
    val stamp = "1796745960000-0000-3f2a9c1b"
    val profiles = SyncRecord("preferences", "pref:bank_profiles", stamp, null, mapOf("value" to SyncGroup(stamp, null, JsonObject(mapOf("value" to JsonPrimitive(text))))))
    privateStore.stage(pc, listOf(profiles))

    assertNull(privateStore.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)
    assertEquals(text, kept.rows.getValue("preferences/pref:bank_profiles")["value"])
    assertEquals("0", db.one("SELECT count(*) FROM preferences"))
    assertEquals("0", db.one("SELECT count(*) FROM preferences WHERE value LIKE '%Northwind%'"))
    assertEquals(stamp, db.one("SELECT born FROM sync_rows WHERE uid = 'pref:bank_profiles'"))
    assertEquals(0, privateStore.readFeed(pc, SyncCursor(privateStore.epoch(), 0), 10, 1_000_000).records.count { it.uid == "pref:bank_profiles" }, "The PC's record isn't sent back to it")
  }

  @Test
  fun a_setting_that_stays_on_its_device_is_never_sent_or_taken_in() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    // Made up: a phone that somehow has bank sync's setup in its preferences, beside a synced key.
    db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES ('made-up setup', 'pref:teller_setup', '')")
    db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES ('150000', 'pref:monthly_budget_cents', '')")
    store.turnOn(now)
    val sent = store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records.map { it.uid }
    assertEquals(listOf("pref:monthly_budget_cents"), sent)
    val stamp = "1796745960000-0000-3f2a9c1b"
    val planted = SyncRecord("preferences", "pref:pay_proposal", stamp, null, mapOf("value" to SyncGroup(stamp, null, JsonObject(mapOf("value" to JsonPrimitive("made up"))))))
    store.stage(pc, listOf(planted))
    assertEquals(0, store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).merged)
    assertNull(db.one("SELECT uid FROM preferences WHERE uid = 'pref:pay_proposal'"))
  }

  @Test
  fun a_setting_in_no_list_is_refused_and_one_already_held_is_dropped() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES ('mine', 'pref:ai.base_url', '')")
    store.turnOn(now)
    val stamp = "1796745960000-0000-3f2a9c1b"
    fun pref(uid: String, value: String, at: String = stamp) = SyncRecord("preferences", uid, at, null, mapOf("value" to SyncGroup(at, null, JsonObject(mapOf("value" to JsonPrimitive(value))))))
    // Kept by a version that didn't check: one waiting, one held whole, and one held whole under another record's name.
    db.exec("INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('preferences', 'pref:ai.mcp.enabled', ?, 'write:19')", SyncJson.text(pref("pref:ai.mcp.enabled", "1")))
    db.exec("INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('preferences', 'pref:teller_setup', ?, NULL)", SyncJson.text(pref("pref:teller_setup", "planted")))
    val inDisguise = "7a000000-0000-4000-8000-000000000041"
    db.exec("INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('items', ?, ?, NULL)", inDisguise, SyncJson.text(pref("pref:ai.base_url", "planted")))
    db.exec("INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('items', ?, ?, ?, NULL, 900, NULL)", inDisguise, stamp, stamp)
    assertEquals(emptyList(), store.readFeed(pc, SyncCursor("x", 0), 10, 1_000_000).records)
    db.exec("DELETE FROM sync_held WHERE table_name = 'items'")
    db.exec("DELETE FROM sync_rows WHERE table_name = 'items'")

    val delete = SyncRecord("preferences", "pref:ai.base_url", stamp, "1796745961000-0000-3f2a9c1b", emptyMap())
    store.stage(pc, listOf(pref("pref:ai.base_url", "planted", "1797745960000-0000-3f2a9c1b"), delete, pref("pref:wait_hours", "36")))
    val result = store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now)
    assertNull(result.refused, "A refused setting's stamp doesn't stop the rest")
    assertEquals(listOf("preferences/pref:wait_hours"), result.written)
    assertEquals("mine", db.one("SELECT value FROM preferences WHERE uid = 'pref:ai.base_url'"))
    assertEquals("2", db.one("SELECT count(*) FROM preferences"), "Only the one that was there and the synced one")
    assertEquals("0", db.one("SELECT count(*) FROM sync_held"))
    assertEquals(SyncCursor("pc-epoch", 1), store.cursorFor(pc), "The PC isn't asked for them again")
  }

  @Test
  fun a_failed_statement_names_the_sqlite_code_a_held_record_waits_for() = SyncDbTesting.withDatabase { db ->
    db.exec("CREATE TEMP TABLE made_up (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")
    db.exec("INSERT INTO made_up (name) VALUES ('one')")
    val unique = runCatching { db.exec("INSERT INTO made_up (name) VALUES ('one')") }.exceptionOrNull()
    assertEquals(19, unique?.let(::sqliteCode), "$unique")
    val notNull = runCatching { db.exec("INSERT INTO made_up (name) VALUES (NULL)") }.exceptionOrNull()
    assertEquals(19, notNull?.let(::sqliteCode), "$notNull")
    val mismatch = runCatching { db.exec("INSERT INTO made_up (id, name) VALUES ('not a number', 'two')") }.exceptionOrNull()
    assertEquals(20, mismatch?.let(::sqliteCode), "$mismatch")
    assertNull(sqliteCode(IllegalStateException("not SQLite's")))
  }
}
