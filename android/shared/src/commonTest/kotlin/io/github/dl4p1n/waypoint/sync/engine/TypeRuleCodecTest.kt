package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * calendar_type_rules on the phone, as sync/schema.json maps it: the calendar by its uid into calendar_id, the other
 * columns by name, and the same record read back. The shared wire vectors check the rest. Made-up values.
 */
class TypeRuleCodecTest {
  private val born = "1796850000000-0000-77d0e1aa"
  private val calendarUid = "c0000000-0000-4000-8000-000000000001"
  private val ruleUid = "c1000000-0000-4000-8000-000000000001"

  private fun group(vararg values: Pair<String, Any?>) =
    SyncGroup(born, null, JsonObject(values.associate { (k, v) -> k to (when (v) { null -> JsonNull; is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }) }))

  @Test
  fun a_rule_lands_in_its_table_with_the_calendar_resolved_and_reads_back_the_same() = runBlocking<Unit> {
    val db = MemoryPhoneDb()
    val calendarId = db.insertNow("calendars", mapOf("name" to "Made-up family", "added_at" to "2026-12-09T09:00:00", "uid" to calendarUid, "changed_at" to "x"))
    val record =
      SyncRecord(
        "calendar_type_rules",
        ruleUid,
        born,
        null,
        linkedMapOf(
          "calendar" to group("calendar" to calendarUid),
          "rule" to group("scope" to "series", "key" to "made-up-uid-1"),
          "type" to group("type" to "Exam"),
          "hidden" to group("hidden" to false),
          "remind" to group("remind_before" to null),
          "label" to group("title" to "Quiz 1"),
          "made" to group("created_at" to "2026-12-09T10:00:00"),
          "removed" to group("removed_at" to null),
        ),
      )
    val codec = PhoneCodec(VectorSchema.schema, WireVectors.zone, db, WireVectors.PHONE)
    codec.write(record, 1, "3f2a9c1b", shown = true)
    val row = db.rows("calendar_type_rules").single()
    assertEquals(calendarId, row["calendar_id"])
    assertEquals(listOf<Any?>("series", "made-up-uid-1", "Exam", 0L, null, "Quiz 1", "2026-12-09T10:00:00", null), listOf("scope", "key", "type", "hidden", "remind_before", "title", "created_at", "removed_at").map { row[it] })
    assertEquals(record.groups, codec.read("calendar_type_rules", ruleUid)!!.groups)
  }
}
