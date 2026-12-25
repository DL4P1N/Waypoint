package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.SyncFiles
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.list
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.text
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Every merge vector, on the shared database through [RoomSyncStore]: the local records are written into an in-memory
 * database the way the phone keeps them, the incoming set is staged and merged, and what the phone then reads back
 * must be what the vector expects. A case that runs on the PC is checked for its records (the phone holds the tables
 * it has no page for); a phone case also for sync_held and what was written. Each merge reads only the records it
 * needs ([MergeNeeds]) and must decide what it would from all of them.
 */
class SyncMergeDbTest {
  @Test
  fun every_merge_vector_merges_on_the_database_as_it_says() {
    val cases = SyncFiles.files("merge").flatMap { file -> SyncFiles.load(file).getValue("cases").jsonArray.mapIndexed { i, c -> Triple(file, i, c.jsonObject) } }
    assertTrue(cases.isNotEmpty())
    val failures = ArrayList<String>()
    for ((file, index, case) in cases) {
      val name = "$file [$index] ${text(case, "name")}"
      SyncDbTesting.withDatabase { db -> runCatching { mergeCase(db, case, name) }.exceptionOrNull()?.let { failures += "$name: ${it.message}" } }
    }
    assertEquals(emptyList(), failures)
  }

  private suspend fun mergeCase(db: WaypointDatabase, case: JsonObject, name: String) {
    val device = text(case, "device")!!
    val peer = text(case, "peer")!!
    val devices = case.getValue("devices").jsonObject.mapValues { it.value.jsonPrimitive.content }
    val phone = text(case, "here") == "phone"
    val clock = case.getValue("clock").jsonObject
    SyncDbTesting.turnOn(db, device.take(8), clock.getValue("wall").jsonPrimitive.long, clock.getValue("counter").jsonPrimitive.int)
    val identity =
      object : SyncIdentity by MemorySyncIdentity(device) {
        override fun kindOf(device8: String) = devices[device8]
      }
    val schema = VectorSchema.schema
    val merger = SyncMerger(schema, SyncApp.PHONE, identity::kindOf)
    val local = list(case, "local").map { phoneGroups(SyncJson.record(it)) to text(it, "via") }
    val byKey = local.associate { (r, _) -> "${r.table}/${r.uid}" to r }
    db.write { sql ->
      val codec = PhoneCodec(schema, TimeZone.UTC, SqlitePhoneDb(sql), device.take(8))
      sql.exec("UPDATE sync_clock SET applying = 1")
      repeat(2) { for ((r, via) in local.sortedBy { schema.order(it.first.table) }) codec.write(r, 0, via, r.gone == null && merger.shows(r) { byKey[it] }) }
      for (h in list(case, "local_held")) text(h, "waiting_for")?.let { codec.writeWaiting(SyncJson.record(h.getValue("record").jsonObject), it) }
      sql.exec("UPDATE sync_clock SET applying = 0")
    }
    val store = RoomSyncStore(db, schema, identity, zone = { TimeZone.UTC })
    // Each case is decided twice: from the records the merge asks for, and from every record. The two must agree.
    var differs: String? = null
    store.comparedWithAll = { differs = it }
    store.stage(peer, case.getValue("incoming").jsonArray.map { phoneGroups(SyncJson.record(it.jsonObject)) })
    val result = store.mergeStaged(peer, SyncCursor("e", 1), Instant.fromEpochMilliseconds(case.getValue("now").jsonPrimitive.long))
    assertEquals(null, result.refused, "$name: refused")
    assertEquals(null, differs, "$name: reading only what the merge needs")

    val expect = case.getValue("expect").jsonObject
    val (known, held) = db.write { sql -> PhoneCodec(schema, TimeZone.UTC, SqlitePhoneDb(sql), device.take(8)).readAll() }
    val want = list(expect, "records").map { phoneGroups(SyncJson.record(it)) to text(it, "via") }
    val wantKeys = want.map { (r, _) -> "${r.table}/${r.uid}" }.toSet()
    assertEquals(wantKeys.sorted(), known.keys.sorted(), "$name: which records")
    for ((r, via) in want) {
      val got = known.getValue("${r.table}/${r.uid}")
      assertEquals(SyncDbTesting.plain(r), SyncDbTesting.projected(got.record, r), "$name: ${r.table}/${r.uid}")
      assertEquals(via, got.via, "$name: via of ${r.table}/${r.uid}")
    }
    val waiting = held.filterValues { it.waitingFor != null }.mapValues { it.value.waitingFor }
    val wantWaiting = list(expect, "held").filter { text(it, "waiting_for") != null }.associate { h -> SyncJson.record(h.getValue("record").jsonObject).let { "${it.table}/${it.uid}" } to text(h, "waiting_for") }
    assertEquals(wantWaiting, waiting, "$name: waiting")
    if (phone) {
      val wantHeld = list(expect, "held").map { h -> SyncJson.record(h.getValue("record").jsonObject).let { "${it.table}/${it.uid}" } }.sorted()
      assertEquals(wantHeld, held.keys.sorted(), "$name: held")
      assertEquals(expect.getValue("written").jsonArray.map { it.jsonPrimitive.content }.sorted(), result.written.sorted(), "$name: written")
    }
    val after = db.write { RoomSyncStore.clock(it) }!!
    val wantClock = expect.getValue("clock").jsonObject
    assertEquals(wantClock.getValue("wall").jsonPrimitive.long to wantClock.getValue("counter").jsonPrimitive.int, after.wall to after.counter, "$name: clock")
    assertEquals("0", db.write { it.text("SELECT applying FROM sync_clock") }, "$name: nothing logged while applying")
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
}
