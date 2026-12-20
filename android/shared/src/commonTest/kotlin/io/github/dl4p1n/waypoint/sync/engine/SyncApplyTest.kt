package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.SyncFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

/**
 * One record the phone's database won't take never stops a merge (docs/design/sync-design.md 2.6): it waits in sync_held
 * with its stamps and is tried again after the next merge, or is skipped when a value can't be read, while the rest
 * lands. All the data is made up.
 */
class SyncApplyTest {
  private class Refusal : RuntimeException("made up refusal")

  /** The phone's tables in memory, refusing the item titled Made up refused while [refusing] is on. */
  private class RefusingDb(private val inner: MemoryPhoneDb) : PhoneDb by inner {
    var refusing = true

    override suspend fun insert(table: String, values: Map<String, Any?>): Long {
      if (refusing && table == "items" && values["title"] == "Made up refused") throw Refusal()
      return inner.insert(table, values)
    }

    override suspend fun update(table: String, where: Map<String, Any?>, values: Map<String, Any?>) {
      if (refusing && table == "lists" && values["name"] == "Made up refused") throw Refusal()
      inner.update(table, where, values)
    }
  }

  private val schema = SyncSchema(SyncFiles.schema)
  private val db = RefusingDb(MemoryPhoneDb())
  private val codec = PhoneCodec(schema, TimeZone.UTC, db, "77d0e1aa")
  private val merger = SyncMerger(schema, SyncApp.PHONE) { null }
  private val logs = ArrayList<String>()
  private var seq = 0L

  private fun stamp(second: Int) = Stamp.format(BASE + second * 1000L, 0, "3f2a9c1b")

  private fun item(uid: String, title: String, extra: String = ""): SyncRecord =
    SyncJson.parse(
      """{"t":"items","u":"$uid","born":"${stamp(1)}","gone":null,"g":{
        "kind":{"s":"${stamp(1)}","v":{"kind":"Task"}},
        "text":{"s":"${stamp(1)}","v":{"title":"$title","body":null,"edited_at":null}}$extra}}"""
    )

  private suspend fun merge(vararg incoming: SyncRecord): Map<String, String?> {
    val (known, held) = codec.readAll()
    val outcome = merger.merge(PC, BASE + 60_000, HlcClock(BASE, 0), known, held, incoming.toList())
    val applied = SyncApply(schema, db, codec, merger, { if (it is Refusal) "write:19" else null }, logs::add).write(known, held, outcome, seq)
    seq = applied.seq
    return applied.left
  }

  private suspend fun titles() = db.select("items", emptyMap()).map { it["title"] }.sortedBy { it as String }

  private suspend fun waiting() = db.select("sync_held", emptyMap()).associate { it["uid"] to it["waiting_for"] }

  @Test
  fun aRecordTheDatabaseRefusesWaitsAndTheRestLands() = runBlocking<Unit> {
    val left = merge(item(A, "Made up refused"), item(C, "Made up laundry"))

    assertEquals(mapOf("items/$A" to "write:19"), left)
    assertEquals(listOf("Made up laundry"), titles())
    assertEquals(mapOf<Any?, Any?>(A to "write:19"), waiting())
    assertTrue(db.select("sync_rows", mapOf("uid" to A)).isEmpty())
    assertTrue(logs.single().contains("items/$A"))
    assertFalse(logs.single().contains("Made up"))

    // Tried again after the next merge, even one with nothing new in it.
    db.refusing = false
    assertEquals(emptyMap<String, String?>(), merge())
    assertEquals(listOf("Made up laundry", "Made up refused"), titles())
    assertEquals(emptyMap<Any?, Any?>(), waiting())
    assertEquals(stamp(1), db.select("sync_rows", mapOf("uid" to A)).single()["born"])
  }

  @Test
  fun aRenameTheDatabaseRefusesLeavesTheNameTheListHad() = runBlocking<Unit> {
    fun list(name: String, second: Int) =
      SyncJson.parse(
        """{"t":"lists","u":"$A","born":"${stamp(1)}","gone":null,"g":{
          "name":{"s":"${stamp(second)}","v":{"name":"$name"}},
          "made":{"s":"${stamp(1)}","v":{"created_at":"2026-12-08T08:00:00"}}}}"""
      )
    suspend fun name() = db.select("lists", emptyMap()).single()["name"]
    merge(list("Made up trip", 1))

    assertEquals(mapOf<String, String?>("lists/$A" to "write:19"), merge(list("Made up refused", 5), item(C, "Made up laundry")))
    assertEquals("Made up trip", name())
    assertEquals(listOf("Made up laundry"), titles())
    assertEquals(mapOf<Any?, Any?>(A to "write:19"), waiting())
    assertEquals(1, logs.size)

    db.refusing = false
    assertEquals(emptyMap<String, String?>(), merge())
    assertEquals("Made up refused", name())
    assertEquals(emptyMap<Any?, Any?>(), waiting())
  }

  @Test
  fun aRecordWithAValueThatCantBeReadIsSkippedAndLoggedWithoutIt() = runBlocking<Unit> {
    val bad = item(B, "Made up private words", """,
        "schedule":{"s":"${stamp(1)}","v":{"due_date":"not a date"}}""")

    val left = merge(bad, item(C, "Made up laundry"))

    assertEquals(mapOf<String, String?>("items/$B" to null), left)
    assertEquals(listOf("Made up laundry"), titles())
    assertEquals(emptyMap<Any?, Any?>(), waiting())
    assertTrue(db.select("sync_rows", mapOf("uid" to B)).isEmpty())
    assertTrue(logs.single().contains("items/$B"))
    assertFalse(logs.single().contains("Made up") || logs.single().contains("not a date"))
  }

  @Test
  fun aRecordHeldWholeBeforeThePhoneHadItsTableLandsInItAtTheNextMerge() = runBlocking<Unit> {
    // An older phone kept work hours whole in sync_held, with no table for them.
    val hours =
      SyncJson.parse(
        """{"t":"work_hours","u":"$D","born":"${stamp(1)}","gone":null,"g":{
          "day":{"s":"${stamp(1)}","v":{"day":"Monday"}},
          "start_time":{"s":"${stamp(1)}","v":{"start_time":"09:00"}},
          "end_time":{"s":"${stamp(1)}","v":{"end_time":"17:00"}}}}"""
      )
    codec.write(hours, ++seq, PC, shown = false)
    assertEquals(mapOf<Any?, Any?>(D to null), waiting())

    assertEquals(emptyMap<String, String?>(), merge())

    assertEquals(listOf("Monday"), db.select("work_hours", emptyMap()).map { it["day"] })
    assertEquals(emptyMap<Any?, Any?>(), waiting())
    assertEquals(hours, codec.read("work_hours", D))
  }

  companion object {
    private const val D = "7a000000-0000-4000-8000-0000000000d4"
    private const val BASE = 1796754600000L
    private const val PC = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
    private const val A = "1a000000-0000-4000-8000-0000000000a1"
    private const val B = "1a000000-0000-4000-8000-0000000000b2"
    private const val C = "1a000000-0000-4000-8000-0000000000c3"
  }
}
