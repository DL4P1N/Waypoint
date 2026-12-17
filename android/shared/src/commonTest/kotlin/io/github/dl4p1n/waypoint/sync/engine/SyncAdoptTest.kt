package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncAdopt
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.SyncFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A phone that held the PC's doses, waits and feedback before it had a place for them takes them in at its next merge,
 * with their stamps (docs/design/sync-design.md 1.2), and sends nothing new for it. All the data is made up.
 */
class SyncAdoptTest {
  private val schema = SyncSchema(SyncFiles.schema)
  private val db = MemoryPhoneDb()
  private val codec = PhoneCodec(schema, TimeZone.UTC, db, "77d0e1aa")
  private val merger = SyncMerger(schema, SyncApp.PHONE) { null }

  private fun stamp(second: Int) = Stamp.format(BASE + second * 1000L, 0, "3f2a9c1b")

  /** An item the phone has, as an older version kept it: dose and waiting held in sync_fields. */
  private fun olderItem() {
    db.insertNow("items", mapOf("id" to 1L, "kind" to "Reminder", "title" to "Made up vitamin", "due_date" to "2026-12-09", "recurrence" to "Day/1/", "uid" to ITEM, "changed_at" to "2026-12-08T16:00:00.000Z"))
    db.replaceNow("sync_rows", mapOf("table_name" to "items", "uid" to ITEM, "born" to stamp(1), "hlc" to stamp(3), "gone" to null, "seq" to 4L, "via" to PC))
    db.replaceNow("sync_fields", mapOf("table_name" to "items", "uid" to ITEM, "grp" to "dose", "stamp" to stamp(2), "base" to null, "held" to """{"dose":true}"""))
    db.replaceNow(
      "sync_fields",
      mapOf(
        "table_name" to "items", "uid" to ITEM, "grp" to "waiting", "stamp" to stamp(3), "base" to null,
        "held" to """{"waiting":{"who":"Prof. Ash","topic":null,"since":"2026-12-08T10:05:00","follow_up_on":"2026-12-11","email":null,"replied_at":null,"reply_from":null,"reply_subject":null}}""",
      ),
    )
  }

  @Test
  fun heldDoseAndWaitMoveIntoTheirNewPlacesWithTheirStamps() = runBlocking<Unit> {
    olderItem()

    assertEquals(listOf("items/$ITEM"), codec.adoptHeldFields())

    assertEquals(1L, db.select("items", mapOf("uid" to ITEM)).single()["dose"])
    val wait = db.select("waiting_on", emptyMap()).single()
    assertEquals("Prof. Ash", wait["who"])
    assertEquals(1L, wait["item_id"])
    assertEquals("2026-12-11", wait["follow_up_on"])
    val fields = db.select("sync_fields", mapOf("uid" to ITEM)).associateBy { it["grp"] }
    assertEquals(stamp(2), fields.getValue("dose")["stamp"])
    assertEquals(stamp(3), fields.getValue("waiting")["stamp"])
    assertNull(fields.getValue("dose")["held"])
    assertNull(fields.getValue("waiting")["held"])
    // Read back, it's the same record as before, so nothing new goes to the PC.
    val read = codec.read("items", ITEM)!!
    assertEquals("true", read.groups.getValue("dose").value.getValue("dose").jsonPrimitive.content)
    assertEquals("Prof. Ash", read.groups.getValue("waiting").value.getValue("waiting").jsonObject.getValue("who").jsonPrimitive.content)
    assertEquals(4L, db.select("sync_rows", mapOf("uid" to ITEM)).single()["seq"])
    // Run again, there's nothing left to take.
    assertEquals(emptyList<String>(), codec.adoptHeldFields())
  }

  @Test
  fun aWaitThatEndsReadsAsNull() = runBlocking<Unit> {
    olderItem()
    codec.adoptHeldFields()
    db.delete("waiting_on", emptyMap())
    assertEquals(JsonNull, codec.read("items", ITEM)!!.groups.getValue("waiting").value.getValue("waiting"))
  }

  @Test
  fun aDoseTakenHeldWholeIsWrittenAtTheNextMerge() = runBlocking<Unit> {
    olderItem()
    codec.adoptHeldFields()
    val taken =
      SyncJson.parse(
        """{"t":"dose_taken","u":"$TAKEN","born":"${stamp(5)}","gone":null,"g":{
          "item":{"s":"${stamp(5)}","v":{"item":"$ITEM"}},
          "due_on":{"s":"${stamp(5)}","v":{"due_on":"2026-12-08"}},
          "taken_at":{"s":"${stamp(5)}","v":{"taken_at":"2026-12-08T08:12:00"}}}}"""
      )
    // As an older version kept it: whole, in sync_held.
    db.replaceNow("sync_rows", mapOf("table_name" to "dose_taken", "uid" to TAKEN, "born" to stamp(5), "hlc" to stamp(5), "gone" to null, "seq" to 5L, "via" to PC))
    db.replaceNow("sync_held", mapOf("table_name" to "dose_taken", "uid" to TAKEN, "record" to SyncJson.text(taken), "waiting_for" to null))

    val (known0, held0) = codec.readAll()
    val (known, held) = SyncAdopt.wholeRecords(schema, merger, known0, held0)
    assertEquals(HeldRecord(taken, SyncAdopt.WAITING), held["dose_taken/$TAKEN"])
    assertTrue("dose_taken/$TAKEN" !in known)

    val outcome = merger.merge(PC, BASE + 60_000, HlcClock(BASE, 0), known, held, emptyList())
    SyncApply(schema, db, codec, merger, { null }, {}).write(known, held, outcome, 5)

    val row = db.select("dose_taken", emptyMap()).single()
    assertEquals(1L, row["item_id"])
    assertEquals("2026-12-08", row["due_on"])
    assertTrue(db.select("sync_held", emptyMap()).isEmpty())
    assertTrue(outcome.sendBack.isEmpty())
    assertEquals(taken, codec.read("dose_taken", TAKEN))
  }

  @Test
  fun aRecordThePhoneStillCantShowStaysHeld() = runBlocking<Unit> {
    // A feed event: the phone has no calendar_events table yet. (Expenses moved to the phone's expenses table.)
    val event =
      SyncJson.parse(
        """{"t":"calendar_events","u":"$EXPENSE","born":"${stamp(1)}","gone":null,"g":{
          "feed":{"s":"${stamp(1)}","v":{"title":"Made up quiz","course":null,"due_date":"2026-12-10","due_at":null}}}}"""
      )
    val held = mapOf("calendar_events/$EXPENSE" to HeldRecord(event, null))
    val (_, after) = SyncAdopt.wholeRecords(schema, merger, emptyMap(), held)
    assertEquals(held, after)
  }

  companion object {
    private const val BASE = 1796754600000L
    private const val PC = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
    private const val ITEM = "1a000000-0000-4000-8000-0000000000e1"
    private const val TAKEN = "4d000000-0000-4000-8000-0000000000e2"
    private const val EXPENSE = "1a000000-0000-4000-8000-0000000000e3"
  }
}
