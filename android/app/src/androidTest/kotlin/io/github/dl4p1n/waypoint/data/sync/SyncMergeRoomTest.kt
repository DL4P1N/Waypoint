package io.github.dl4p1n.waypoint.data.sync

import io.github.dl4p1n.waypoint.data.sync.SyncRoomTesting.list
import io.github.dl4p1n.waypoint.data.sync.SyncRoomTesting.text
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Every merge vector, on Room: the local records are written into an in-memory database the way the phone keeps
 * them, the incoming set is staged and merged by RoomSyncStore, and what the phone then reads back must be what the
 * vector expects. A case that runs on the PC is checked for its records (the phone holds the tables it has no page
 * for); a phone case also for sync_held and what was written.
 */
@RunWith(Parameterized::class)
class SyncMergeRoomTest(private val file: String, private val index: Int, private val name: String) {

  @Test
  fun merges_on_room_as_the_vector_says() = runTest {
    val case = SyncRoomTesting.vectors(file).getValue("cases").jsonArray[index].jsonObject
    val device = text(case, "device")!!
    val peer = text(case, "peer")!!
    val devices = case.getValue("devices").jsonObject.mapValues { it.value.jsonPrimitive.content }
    val phone = text(case, "here") == "phone"
    val clock = case.getValue("clock").jsonObject
    val db = SyncRoomTesting.memory()
    try {
      SyncRoomTesting.turnOn(db, device.take(8), clock.getValue("wall").jsonPrimitive.long, clock.getValue("counter").jsonPrimitive.int)
      val identity =
        object : SyncIdentity by MemorySyncIdentity(device) {
          override fun kindOf(device8: String) = devices[device8]
        }
      val schema = SyncRoomTesting.schema
      val sql = db.openHelper.writableDatabase
      val codec = PhoneCodec(schema, ZoneOffset.UTC, RoomPhoneDb(sql), device.take(8))
      val merger = SyncMerger(schema, SyncApp.PHONE, identity::kindOf)
      val local = list(case, "local").map { phoneGroups(SyncJson.record(it)) to text(it, "via") }
      val byKey = local.associate { (r, _) -> "${r.table}/${r.uid}" to r }
      db.runInTransaction {
        sql.execSQL("UPDATE sync_clock SET applying = 1")
        repeat(2) { for ((r, via) in local.sortedBy { schema.order(it.first.table) }) codec.write(r, 0, via, r.gone == null && merger.shows(r) { byKey[it] }) }
        for (h in list(case, "local_held")) text(h, "waiting_for")?.let { codec.writeWaiting(SyncJson.record(h.getValue("record").jsonObject), it) }
        sql.execSQL("UPDATE sync_clock SET applying = 0")
      }
      val store = RoomSyncStore(db, schema, identity, zone = { ZoneOffset.UTC })
      store.stage(peer, case.getValue("incoming").jsonArray.map { phoneGroups(SyncJson.record(it.jsonObject)) })
      val result = store.mergeStaged(peer, SyncCursor("e", 1), Instant.ofEpochMilli(case.getValue("now").jsonPrimitive.long))
      assertEquals("$name: refused", null, result.refused)

      val expect = case.getValue("expect").jsonObject
      val (known, held) = db.runInTransaction<Pair<Map<String, KnownRecord>, Map<String, HeldRecord>>> { codec.readAll() }
      val want = list(expect, "records").map { phoneGroups(SyncJson.record(it)) to text(it, "via") }
      val wantKeys = want.map { (r, _) -> "${r.table}/${r.uid}" }.toSet()
      assertEquals("$name: which records", wantKeys.sorted(), known.keys.sorted())
      for ((r, via) in want) {
        val got = known.getValue("${r.table}/${r.uid}")
        assertEquals("$name: ${r.table}/${r.uid}", SyncRoomTesting.plain(r), SyncRoomTesting.projected(got.record, r))
        assertEquals("$name: via of ${r.table}/${r.uid}", via, got.via)
      }
      val waiting = held.filterValues { it.waitingFor != null }.mapValues { it.value.waitingFor }
      val wantWaiting = list(expect, "held").filter { text(it, "waiting_for") != null }.associate { h -> SyncJson.record(h.getValue("record").jsonObject).let { "${it.table}/${it.uid}" } to text(h, "waiting_for") }
      assertEquals("$name: waiting", wantWaiting, waiting)
      if (phone) {
        val wantHeld = list(expect, "held").map { h -> SyncJson.record(h.getValue("record").jsonObject).let { "${it.table}/${it.uid}" } }.sorted()
        assertEquals("$name: held", wantHeld, held.keys.sorted())
        assertEquals("$name: written", expect.getValue("written").jsonArray.map { it.jsonPrimitive.content }.sorted(), result.written.sorted())
      }
      val after = RoomSyncStore.clock(sql)!!
      val wantClock = expect.getValue("clock").jsonObject
      assertEquals("$name: clock", wantClock.getValue("wall").jsonPrimitive.long to wantClock.getValue("counter").jsonPrimitive.int, after.wall to after.counter)
      assertEquals("$name: nothing logged while applying", 0, (sql.query("SELECT applying FROM sync_clock").use { it.moveToFirst(); it.getInt(0) }))
    } finally {
      db.close()
    }
  }

  /**
   * The vectors list only the groups each case needs. A To do item on the phone always has its steps, filter, dose
   * and waiting groups, so every side of the case gets them, empty (not a dose, no wait) and at birth, which changes
   * no outcome.
   */
  private fun phoneGroups(r: SyncRecord): SyncRecord {
    val kind = (r.groups["kind"]?.value?.get("kind") as? JsonPrimitive)?.content
    if (r.table != "items" || r.gone != null || kind !in setOf("Task", "Deadline", "Reminder", "Event", "Exam", "Shopping")) return r
    val blank = mapOf("steps" to ("parent_item" to JsonNull), "filter" to ("filter" to JsonNull), "dose" to ("dose" to JsonPrimitive(false)), "waiting" to ("waiting" to JsonNull))
    val extra = blank.filterKeys { it !in r.groups }.mapValues { (_, f) -> SyncGroup(r.born, null, JsonObject(mapOf(f))) }
    return r.copy(groups = r.groups + extra)
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0} {1} {2}")
    fun cases(): List<Array<Any>> =
      SyncRoomTesting.mergeFiles().flatMap { f ->
        SyncRoomTesting.vectors(f).getValue("cases").jsonArray.mapIndexed { i, c -> arrayOf<Any>(f, i, (c as JsonObject)["name"]!!.jsonPrimitive.content.take(60)) }
      }
  }
}
