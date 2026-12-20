package io.github.dl4p1n.waypoint.sync.engine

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
  fun a_restore_puts_the_backup_back_on_every_device() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    db.item("7a000000-0000-4000-8000-000000000021", "Kept in the backup")
    store.turnOn(now)
    db.item("7a000000-0000-4000-8000-000000000022", "Made after the backup")
    val epoch = store.epoch()
    val bornBefore = db.one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'")!!
    // The backup was made before the second item, and before sync was on: its tables go in as they were.
    db.write { sql ->
      val before = SyncRestore.before(sql)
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
    assertNotNull(db.one("SELECT gone FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000022'"), "What it doesn't hold is deleted everywhere")
    assertEquals("0", db.one("SELECT applying FROM sync_clock"))
    assertNotNull(db.one("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_log_items_%'"), "The change log's triggers are back")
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
