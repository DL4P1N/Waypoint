package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * A merge on the phone reads only the records it needs ([MergeNeeds]). These are the records no incoming record names,
 * that a rule reads all the same: each case is decided from what was read and from every record
 * ([RoomSyncStore.comparedWithAll]), and the two must agree. The merge vectors and the random runs do the same at
 * large (SyncMergeDbTest, SyncFuzzTest).
 */
class MergeNeedsTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val now = Instant.parse("2026-12-08T16:05:00Z")
  private val born = "1796742000000-0000-3f2a9c1b"
  private val later = "1796745900000-0000-3f2a9c1b"
  private val item = "1a000000-0000-4000-8000-000000000001"
  private var seq = 0L

  private fun store(db: WaypointDatabase) = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { TimeZone.UTC }, privateRows = MemoryPrivateRows())

  private suspend fun RoomSyncStore.take(vararg records: SyncRecord) {
    stage(pc, records.toList())
    assertNull(mergeStaged(pc, SyncCursor("pc-epoch", ++seq), now).refused)
  }

  private fun record(text: String): SyncRecord = SyncJson.record(Json.parseToJsonElement(text).jsonObject)

  private fun history(uid: String, stamp: String, action: String, item: String, source: String = "Capture", due: String? = "2026-12-08", undoes: String? = null): SyncRecord {
    val entry = buildJsonObject {
      put("happened_at", "2026-12-08T10:05:00")
      put("action", action)
      put("source", source)
      put("item", item)
      put("kind", "Task")
      put("title", "Made up errand")
      put("course", JsonPrimitive(null as String?))
      put("due_date", JsonPrimitive(due))
      put("next_due_date", JsonPrimitive(null as String?))
      put("usual_date", JsonPrimitive(null as String?))
      put("reminders", JsonPrimitive(null as String?))
      put("undoes", JsonPrimitive(undoes))
    }
    return SyncRecord("item_history", uid, stamp, null, mapOf("entry" to SyncGroup(stamp, null, entry), "shown" to SyncGroup(stamp, null, buildJsonObject { put("hidden", false) })))
  }

  private suspend fun WaypointDatabase.live(table: String): String? = one("SELECT group_concat(uid, ' ') FROM (SELECT uid FROM sync_rows WHERE table_name = ? AND gone IS NULL ORDER BY uid)", table)

  @Test
  fun one_changed_item_among_many_reads_one_record() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    store.take(*(1..200).map { madeUpItem("7a000000-0000-4000-8000-${it.toString().padStart(12, '0')}", "Made up thing $it", born) }.toTypedArray())
    assertTrue(store.lastRead.second, "The first merge looks over everything")

    store.take(madeUpItem("7a000000-0000-4000-8000-000000000007", "Made up thing 7, changed", later).copy(born = born))
    assertEquals(1 to false, store.lastRead)
    assertEquals("Made up thing 7, changed", db.one("SELECT title FROM items WHERE uid = '7a000000-0000-4000-8000-000000000007'"))
    assertEquals("200", db.one("SELECT count(*) FROM items"))

    // A sync that only moves the cursor on reads nothing.
    store.take()
    assertEquals(0 to false, store.lastRead)
  }

  @Test
  fun a_close_that_was_undone_isnt_joined_with_one_that_comes_in() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val done = "2b000000-0000-4000-8000-000000000061"
    val undo = "2b000000-0000-4000-8000-000000000062"
    val again = "2b000000-0000-4000-8000-000000000063"
    // The row that undoes the first Done has no due date, so only what it undoes leads to it.
    store.take(madeUpItem(item, "Made up errand", born), history(done, born, "Done", item), history(undo, born, "Reopened", item, due = null, undoes = done))

    var differs: String? = "not compared"
    store.comparedWithAll = { differs = it }
    store.take(history(again, later, "Done", item))
    assertNull(differs)
    assertEquals("$done $undo $again", db.live("item_history"), "The undone Done isn't a second close of that day, so nothing is taken away")
  }

  @Test
  fun deleting_a_calendar_event_takes_what_only_held_text_ties_to_it() = SyncDbTesting.withDatabase { db ->
    val store = store(db)
    store.turnOn(now)
    val event = "evt-0001@calendar.invalid"
    val step = "1a000000-0000-4000-8000-000000000002"
    val close = "2b000000-0000-4000-8000-000000000071"
    val feed =
      """{"t":"calendar_events","u":"$event","born":"$born","gone":null,"g":{"feed":{"s":"$born","v":{"title":"Made up essay","course":"ENG 101","due_date":"2026-12-11","due_at":null,"calendar":null,"event_uid":"$event","occurrence":"","ends_at":null,"end_date":null,"location":null,"repeats":false}},"type":{"s":"$born","v":{"type":"Deadline","guess":null,"confidence":null,"type_source":"guess","hidden":false}},"close":{"s":"$born","v":{"done":false,"done_at":null,"canceled":false,"reopened":false}},"override":{"s":"$born","v":{"due_override":null,"due_override_at":null}},"nudges":{"s":"$born","v":{"nudges":null,"reminders":[]}}}}"""
    // The phone has no column for a step's event, and keeps the event's own History whole: both name it only in text.
    val steps = buildJsonObject {
      put("parent_item", JsonPrimitive(null as String?))
      put("parent_event", event)
    }
    val stepOfIt = madeUpItem(step, "Made up step", born).let { it.copy(groups = it.groups + ("steps" to SyncGroup(born, null, steps))) }
    store.take(record(feed), stepOfIt, history(close, born, "Done", event, source = "Calendar"), madeUpItem(item, "Made up errand", born))
    assertEquals("1", db.one("SELECT count(*) FROM items WHERE uid = ?", step))
    assertEquals("2", db.one("SELECT count(*) FROM sync_held WHERE waiting_for IS NULL"))

    var differs: String? = "not compared"
    store.comparedWithAll = { differs = it }
    store.take(SyncRecord("calendar_events", event, born, later, emptyMap()))
    assertNull(differs)
    assertEquals("0", db.one("SELECT count(*) FROM items WHERE uid = ?", step), "The step goes with its event")
    assertEquals(item, db.live("items"))
    assertNull(db.live("item_history"))
    assertTrue(store.lastRead.first <= 3, "Only the event, its step and its History were read: ${store.lastRead}")
  }
}
