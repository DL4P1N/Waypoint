package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Lists the PC renamed in one go, such as one given a deleted list's name: they land in that merge whichever is written
 * first, with none left waiting, as on the PC (its ListNameSyncTests). Made-up lists only.
 */
class ListNameSyncTest {
  private val now = Instant.fromEpochMilliseconds(BASE + 600_000)
  private val identity = MemorySyncIdentity("77d0e1aa2b3c4d5e8f60718293a4b5c6")

  private fun stamp(second: Int) = "${BASE + second * 1000L}-0000-3f2a9c1b"

  /** A list as the PC sends it, named at [named] and made and deleted at 1. */
  private fun list(uid: String, name: String, named: Int = 1, deleted: Boolean = false): SyncRecord {
    fun group(field: String, value: String?, at: Int = 1) = SyncGroup(stamp(at), if (at == 1) null else stamp(1), JsonObject(mapOf(field to (value?.let(::JsonPrimitive) ?: JsonNull))))
    return SyncRecord(
      "lists",
      uid,
      stamp(1),
      null,
      mapOf(
        "name" to group("name", name, named),
        "position" to group("position", null),
        "archived" to group("archived_at", if (deleted) "2026-12-08T09:00:00" else null),
        "made" to group("created_at", "2026-12-08T08:00:00"),
      ),
    )
  }

  private suspend fun merge(db: WaypointDatabase, vararg records: SyncRecord) {
    val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
    if (!store.isOn()) store.turnOn(Instant.fromEpochMilliseconds(BASE))
    store.stage(PC, records.toList())
    assertNull(store.mergeStaged(PC, SyncCursor("pc-epoch", 1), now).refused)
    assertEquals("0", db.one("SELECT count(*) FROM sync_held"), "Nothing waits")
  }

  private suspend fun WaypointDatabase.nameOf(uid: String) = one("SELECT name FROM lists WHERE uid = ?", uid)

  @Test
  fun a_list_renamed_to_a_deleted_lists_name_lands_in_the_same_merge() {
    // Written in the order the lists first came here, so each comes first once.
    for ((deleted, renamed) in listOf(LOW to HIGH, HIGH to LOW)) for (deletedFirst in listOf(true, false)) SyncDbTesting.withDatabase { db ->
      val before = listOf(list(deleted, "Camping", deleted = true), list(renamed, "Trip"))
      merge(db, *(if (deletedFirst) before else before.reversed()).toTypedArray())
      val aside = "Camping (deleted ${deleted.takeLast(8)})"
      merge(db, list(renamed, "Camping", named = 5), list(deleted, aside, named = 5, deleted = true))

      assertEquals("Camping", db.nameOf(renamed))
      assertEquals(aside, db.nameOf(deleted))
      assertEquals("2026-12-08T09:00:00", db.one("SELECT archived_at FROM lists WHERE uid = ?", deleted))
    }
  }

  @Test
  fun two_lists_that_traded_names_land_in_one_merge() = SyncDbTesting.withDatabase { db ->
    merge(db, list(LOW, "Camping"), list(HIGH, "Trip"))
    merge(db, list(LOW, "Trip", named = 5), list(HIGH, "Camping", named = 5))

    assertEquals("Trip", db.nameOf(LOW))
    assertEquals("Camping", db.nameOf(HIGH))
  }

  private companion object {
    const val BASE = 1796754600000L
    const val PC = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
    const val LOW = "1a000000-0000-4000-8000-0000000000a1"
    const val HIGH = "1a000000-0000-4000-8000-0000000000b2"
  }
}
