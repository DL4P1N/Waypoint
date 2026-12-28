package io.github.dl4p1n.waypoint.data.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.backup.DatabaseCopy
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.MemoryPrivateRows
import io.github.dl4p1n.waypoint.sync.engine.MemorySyncIdentity
import io.github.dl4p1n.waypoint.sync.engine.MergeSummary
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** RoomSyncStore on the device: turning sync on, the feed, applying a schedule to reminder rows, and a restore. */
class SyncStoreRoomTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val now = Instant.parse("2026-12-08T16:05:00Z")
  private lateinit var db: WaypointDatabase
  private lateinit var sql: SupportSQLiteDatabase
  private val identity = MemorySyncIdentity(phone)
  private val summaries = ArrayList<MergeSummary>()
  private lateinit var store: RoomSyncStore

  @Before
  fun open() {
    db = SyncRoomTesting.memory()
    sql = db.openHelper.writableDatabase
    store = RoomSyncStore(db, SyncRoomTesting.schema, identity, zone = { TimeZone.UTC }) { summaries += it }
  }

  @After fun close() = db.close()

  private fun item(uid: String, title: String): Long {
    sql.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', ?, 0, 0, ?, '')", arrayOf<Any?>(title, uid))
    return one("SELECT id FROM items WHERE uid = '$uid'")!!.toLong()
  }

  private fun one(query: String): String? = sql.query(query).use { if (it.moveToFirst()) it.getString(0) else null }

  @Test
  fun turning_sync_on_logs_every_row_and_the_feed_pages_them() = runTest {
    for (i in 1..3) item("7a000000-0000-4000-8000-00000000000$i", "Made up thing $i")
    assertFalse(store.isOn())
    store.turnOn(now)
    assertTrue(store.isOn())
    assertEquals("Every row is born with one stamp", "1", one("SELECT count(DISTINCT born) FROM sync_rows WHERE table_name = 'items'"))
    assertEquals("3", one("SELECT count(*) FROM sync_rows"))

    val first = store.readFeed(pc, SyncCursor("an old epoch", 9), maxRecords = 2, maxBytes = 1_000_000)
    assertTrue("An old epoch reads the feed from the start", first.reset)
    assertEquals(2, first.records.size)
    assertTrue(first.more)
    val second = store.readFeed(pc, SyncCursor(store.epoch(), first.through), maxRecords = 2, maxBytes = 1_000_000)
    assertEquals(listOf("Made up thing 3"), second.records.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content })
    assertFalse(second.more)

    sql.execSQL("UPDATE sync_rows SET via = ? WHERE uid = '7a000000-0000-4000-8000-000000000001'", arrayOf<Any?>(pc))
    val again = store.readFeed(pc, SyncCursor(store.epoch(), 0), maxRecords = 10, maxBytes = 1_000_000)
    assertEquals("A record the PC sent, unchanged since, isn't sent back to it", 2, again.records.size)
  }

  @Test
  fun a_merged_schedule_rewrites_the_reminders_and_keeps_a_card_that_came_back() = runTest {
    val uid = "7a000000-0000-4000-8000-000000000010"
    val id = item(uid, "Made up errand")
    sql.execSQL("INSERT INTO reminders (item_id, remind_at, follow_up, came_back, uid, changed_at) VALUES ($id, '2026-12-08T09:00:00', 0, 0, '', '')")
    sql.execSQL("INSERT INTO reminders (item_id, remind_at, follow_up, came_back, uid, changed_at) VALUES ($id, '2026-12-08T08:30:00', 0, 1, '', '')")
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
    assertEquals("2026-12-09", one("SELECT due_date FROM items WHERE id = $id"))
    assertEquals("changed_at is the newest stamp's time", "2026-12-08T16:06:00.000Z", one("SELECT changed_at FROM items WHERE id = $id"))
    assertEquals("2026-12-09T09:00:00|Made up note", one("SELECT remind_at || '|' || message FROM reminders WHERE item_id = $id AND came_back = 0"))
    assertEquals("1", one("SELECT count(*) FROM reminders WHERE item_id = $id AND came_back = 0"))
    assertEquals("The card that came back is this phone's own", "2026-12-08T08:30:00", one("SELECT remind_at FROM reminders WHERE item_id = $id AND came_back = 1"))
    assertEquals(SyncCursor("pc-epoch", 4), store.cursorFor(pc))
    assertEquals("The app is told which items are done now", listOf(id), summaries.single().itemsClosed)
    assertEquals("Nothing it applied was logged as this phone's change", stamp, one("SELECT stamp FROM sync_fields WHERE uid = '$uid' AND grp = 'schedule'"))
  }

  @Test
  fun a_restore_puts_the_backup_back_on_every_device() = runTest {
    item("7a000000-0000-4000-8000-000000000021", "Kept in the backup")
    store.turnOn(now)
    val backup = SyncRoomTesting.memory()
    try {
      // The backup was made before the second item, and before sync was on.
      backup.openHelper.writableDatabase.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Kept in the backup', 0, 0, '7a000000-0000-4000-8000-000000000021', '')")
      item("7a000000-0000-4000-8000-000000000022", "Made after the backup")
      val epoch = store.epoch()
      val bornBefore = one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'")!!
      DatabaseCopy.replace(db, backup.openHelper.writableDatabase, SyncRoomTesting.schema, now.toEpochMilliseconds() + 60_000, syncDevice = "77d0e1aa")
      assertNotEquals("A restore makes a new epoch, so peers read the feed again", epoch, store.epoch())
      assertEquals("It keeps this phone's id", "77d0e1aa", sql.withSyncSql { RoomSyncStore.clock(it) }!!.device)
      val born = one("SELECT born FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'")!!
      assertTrue("What the backup holds is stamped again, so it wins everywhere", born > bornBefore)
      assertNull(one("SELECT gone FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000021'"))
      assertEquals("What it doesn't hold isn't sent as deleted: the change log forgets it", "0", one("SELECT count(*) FROM sync_rows WHERE uid = '7a000000-0000-4000-8000-000000000022'"))
      assertEquals("0", one("SELECT applying FROM sync_clock"))
      assertNotNull("The change log's triggers are back", one("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_log_items_%'"))
    } finally {
      backup.close()
    }
  }

  @Test
  fun the_pcs_bank_profiles_stay_out_of_the_database() = runTest {
    val kept = MemoryPrivateRows()
    val privateStore = RoomSyncStore(db, SyncRoomTesting.schema, identity, zone = { TimeZone.UTC }, privateRows = kept)
    privateStore.turnOn(now)
    val text = """{ "checking": { "name": "Northwind Bank checking" }, "brokerage": { "name": "Fabrikam" } }"""
    val stamp = "1796745960000-0000-3f2a9c1b"
    val profiles = SyncRecord("preferences", "pref:bank_profiles", stamp, null, mapOf("value" to SyncGroup(stamp, null, JsonObject(mapOf("value" to JsonPrimitive(text))))))
    privateStore.stage(pc, listOf(profiles))

    assertNull(privateStore.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)
    assertEquals(text, kept.rows.getValue("preferences/pref:bank_profiles")["value"])
    assertEquals("0", one("SELECT count(*) FROM preferences"))
    assertEquals("0", one("SELECT count(*) FROM preferences WHERE value LIKE '%Northwind%'"))
    assertEquals(stamp, one("SELECT born FROM sync_rows WHERE uid = 'pref:bank_profiles'"))
    assertEquals("The PC's record isn't sent back to it", 0, privateStore.readFeed(pc, SyncCursor(privateStore.epoch(), 0), 10, 1_000_000).records.count { it.uid == "pref:bank_profiles" })
  }
}
