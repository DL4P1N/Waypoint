package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.MemoryPrivateRows
import io.github.dl4p1n.waypoint.data.sync.PhoneCodec
import io.github.dl4p1n.waypoint.data.sync.PrivatePhoneDb
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PC's bank profiles on the phone (docs/sync-design.md 1.9): the record merges like any preference, but its value
 * never reaches the database, only the private rows, and only once the caller commits. Every value is made up.
 */
class PrivatePhoneDbTest {
  private val uid = "pref:bank_profiles"
  private val born = "1796744400000-0000-3f2a9c1b"
  private val text = """{ "checking": { "name": "Northwind Bank checking" } }"""

  private fun record(value: String, stamp: String = born) =
    SyncRecord("preferences", uid, born, null, mapOf("value" to SyncGroup(stamp, null, JsonObject(mapOf("value" to JsonPrimitive(value))))))

  @Test
  fun the_value_stays_out_of_the_database_until_committed() {
    val memory = MemoryPhoneDb()
    val kept = MemoryPrivateRows()
    val db = PrivatePhoneDb(memory, MergeVectors.schema, kept)
    PhoneCodec(MergeVectors.schema, WireVectors.zone, db, WireVectors.PHONE).write(record(text), 1, "3f2a9c1b", shown = true)

    assertTrue(memory.rows("preferences").isEmpty())
    assertTrue(kept.rows.isEmpty())
    assertEquals(setOf("preferences/$uid"), db.commit())
    assertEquals(text, kept.rows.getValue("preferences/$uid")["value"])
    assertEquals(1, memory.rows("sync_rows").size)

    // Read back through a fresh view, as the next sync does.
    val again = PhoneCodec(MergeVectors.schema, WireVectors.zone, PrivatePhoneDb(memory, MergeVectors.schema, kept), WireVectors.PHONE)
    assertEquals(JsonPrimitive(text), again.read("preferences", uid)!!.groups.getValue("value").value["value"])
  }

  @Test
  fun other_preferences_still_go_to_the_database() {
    val memory = MemoryPhoneDb()
    val kept = MemoryPrivateRows()
    val db = PrivatePhoneDb(memory, MergeVectors.schema, kept)
    val budget = SyncRecord("preferences", "pref:monthly_budget_cents", born, null, mapOf("value" to SyncGroup(born, null, JsonObject(mapOf("value" to JsonPrimitive("150000"))))))
    PhoneCodec(MergeVectors.schema, WireVectors.zone, db, WireVectors.PHONE).write(budget, 1, null, shown = true)
    db.commit()

    assertEquals("150000", memory.rows("preferences").single()["value"])
    assertTrue(kept.rows.isEmpty())
  }

  @Test
  fun a_write_rolled_back_leaves_the_private_rows_as_they_were() {
    val memory = MemoryPhoneDb()
    val kept = MemoryPrivateRows()
    val db = PrivatePhoneDb(memory, MergeVectors.schema, kept)
    val codec = PhoneCodec(MergeVectors.schema, WireVectors.zone, db, WireVectors.PHONE)
    assertThrows(IllegalStateException::class.java) {
      db.savepoint {
        codec.write(record(text), 1, null, shown = true)
        error("The database wouldn't take the rest")
      }
    }
    assertTrue(db.commit().isEmpty())
    assertTrue(kept.rows.isEmpty())
  }

  @Test
  fun a_phone_restored_without_its_private_rows_takes_the_record_again() {
    // sync_rows came back with the database, but the private rows didn't.
    val memory = MemoryPhoneDb()
    memory.replace("sync_rows", mapOf("table_name" to "preferences", "uid" to uid, "born" to born, "hlc" to born, "gone" to null, "seq" to 1L, "via" to null))
    val codec = PhoneCodec(MergeVectors.schema, WireVectors.zone, PrivatePhoneDb(memory, MergeVectors.schema, MemoryPrivateRows()), WireVectors.PHONE)

    assertNull(codec.read("preferences", uid))
    assertTrue(codec.readAll().first.isEmpty())
  }

  @Test
  fun a_delete_forgets_the_value() {
    val memory = MemoryPhoneDb()
    val kept = MemoryPrivateRows()
    kept.rows["preferences/$uid"] = mapOf("value" to text, "changed_at" to "2026-12-08T15:40:00.000Z")
    val db = PrivatePhoneDb(memory, MergeVectors.schema, kept)
    PhoneCodec(MergeVectors.schema, WireVectors.zone, db, WireVectors.PHONE).write(SyncRecord("preferences", uid, born, "1796751600000-0000-3f2a9c1b", emptyMap()), 2, null, shown = false)
    db.commit()

    assertTrue(kept.rows.isEmpty())
  }
}
