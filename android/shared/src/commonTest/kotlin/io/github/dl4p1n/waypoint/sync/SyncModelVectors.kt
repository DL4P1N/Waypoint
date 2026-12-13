package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.Hlc
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.KnownRecord
import io.github.dl4p1n.waypoint.data.sync.MergeOutcome
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncApp
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.assertEquals

/** The hlc vectors, on the phone's clock (data/sync/Hlc.kt). */
object HlcVectors {
  fun run(case: SyncVectorCase) {
    val j = case.json
    val kind = case.id.substringBefore('[')
    when (kind) {
      "cases" -> {
        var clock = clockOf(j.getValue("clock"))
        for (step in j.getValue("steps").jsonArray.map { it.jsonObject }) {
          if ("tick" in step) {
            val (next, stamp) = clock.tick(step.getValue("tick").jsonPrimitive.long, "3f2a9c1b")
            assertEquals(step.getValue("expect").jsonPrimitive.content, stamp, case.toString())
            clock = next
          } else {
            clock = clock.receive(step.getValue("receive").jsonPrimitive.content, step.getValue("now").jsonPrimitive.long)
            assertEquals(clockOf(step.getValue("expect")), clock, case.toString())
          }
        }
      }
      "mergeReceive" -> {
        val clock = clockOf(j.getValue("clock")).mergeReceive(j.getValue("incoming").jsonArray.map { it.jsonPrimitive.content }, j.getValue("now").jsonPrimitive.long)
        assertEquals(clockOf(j.getValue("expect")), clock, case.toString())
      }
      "parse" -> {
        val parsed = Stamp.parse(j.getValue("text").jsonPrimitive.content)
        val expect = j["expect"]
        if (expect == null || expect is JsonNull) assertEquals(null, parsed, case.toString())
        else {
          val o = expect.jsonObject
          assertEquals(Stamp(o.getValue("wall").jsonPrimitive.long, o.getValue("counter").jsonPrimitive.int, o.getValue("device").jsonPrimitive.content), parsed, case.toString())
        }
      }
      "order" -> assertEquals(j.getValue("expect").jsonPrimitive.int, Stamp.order(j.getValue("a").jsonPrimitive.content, j.getValue("b").jsonPrimitive.content), case.toString())
      "derived" -> assertEquals(j.getValue("expect").jsonPrimitive.content, Hlc.derived(j.getValue("read").jsonArray.map { it.jsonPrimitive.content }), case.toString())
      "agreement" -> assertEquals(j.getValue("expect").jsonPrimitive.content, Hlc.agreement(j.getValue("ours").jsonPrimitive.long, j.getValue("theirs").jsonPrimitive.long), case.toString())
      "ahead" -> assertEquals(j.getValue("expect").jsonPrimitive.content.toBoolean(), Hlc.ahead(j.getValue("stamp").jsonPrimitive.content, j.getValue("now").jsonPrimitive.long), case.toString())
      "ownClockAhead" -> assertEquals(j.getValue("expect").jsonPrimitive.content.toBoolean(), Hlc.ownClockAhead(clockOf(j.getValue("clock")), j.getValue("now").jsonPrimitive.long), case.toString())
      else -> error("Unknown hlc case ${case.id}")
    }
  }

  fun clockOf(e: JsonElement): HlcClock = HlcClock(e.jsonObject.getValue("wall").jsonPrimitive.long, e.jsonObject.getValue("counter").jsonPrimitive.int)
}

/** A merge vector's starting state and expected result, read once for both the pure model and Room. */
class MergeCase(val case: SyncVectorCase) {
  private val j = case.json
  val app: SyncApp = if (j.getValue("here").jsonPrimitive.content == "pc") SyncApp.PC else SyncApp.PHONE
  val device: String = j.getValue("device").jsonPrimitive.content
  val peer: String = j.getValue("peer").jsonPrimitive.content
  val now: Long = j.getValue("now").jsonPrimitive.long
  val clock: HlcClock = HlcVectors.clockOf(j.getValue("clock"))
  val devices: Map<String, String> = j.getValue("devices").jsonObject.mapValues { it.value.jsonPrimitive.content }
  val local: Map<String, KnownRecord> = j.getValue("local").jsonArray.associate { e -> known(e.jsonObject) }
  val held: Map<String, HeldRecord> = (j["local_held"] as? JsonArray).orEmpty().associate { e -> held(e.jsonObject) }
  val incoming = j.getValue("incoming").jsonArray.map { SyncJson.record(it.jsonObject) }
  private val expect = j.getValue("expect").jsonObject

  fun check(outcome: MergeOutcome, label: String = "") {
    val name = "$case$label"
    assertEquals(null, outcome.refused, "$name: refused")
    assertEquals(normalize(expect.getValue("records").jsonArray.map { it.jsonObject }), outcome.records.values.map(::json).sortedBy(::sortKey).joinToString("\n"), "$name: records")
    assertEquals(normalizeHeld(expect.getValue("held").jsonArray.map { it.jsonObject }), outcome.held.values.map(::json).sortedBy(::sortKey).joinToString("\n"), "$name: held")
    assertEquals(strings("send_back").sorted(), outcome.sendBack.sorted(), "$name: send_back")
    assertEquals(strings("written").sorted(), outcome.written.sorted(), "$name: written")
    assertEquals(HlcVectors.clockOf(expect.getValue("clock")), outcome.clock, "$name: clock")
  }

  private fun strings(key: String) = expect.getValue(key).jsonArray.map { it.jsonPrimitive.content }

  companion object {
    fun known(o: JsonObject): Pair<String, KnownRecord> {
      val r = SyncJson.record(o)
      return "${r.table}/${r.uid}" to KnownRecord(r, (o["via"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }

    fun held(o: JsonObject): Pair<String, HeldRecord> {
      val r = SyncJson.record(o.getValue("record").jsonObject)
      return "${r.table}/${r.uid}" to HeldRecord(r, (o["waiting_for"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }

    fun json(k: KnownRecord): JsonObject = JsonObject(SyncJson.toJson(k.record) + ("via" to JsonPrimitive(k.via)))

    fun json(h: HeldRecord): JsonObject = buildJsonObject {
      put("waiting_for", h.waitingFor)
      put("record", SyncJson.toJson(h.record))
    }

    private fun sortKey(o: JsonObject): String {
      val r = (o["record"] as? JsonObject) ?: o
      return r.getValue("t").jsonPrimitive.content + "/" + r.getValue("u").jsonPrimitive.content + "/" + r.getValue("born").jsonPrimitive.content
    }

    fun normalize(records: List<JsonObject>): String = records.map { json(known(it).second) }.sortedBy(::sortKey).joinToString("\n")

    fun normalizeHeld(held: List<JsonObject>): String = held.map { json(held(it).second) }.sortedBy(::sortKey).joinToString("\n")
  }
}

/** The merge vectors on the pure model (data/sync/SyncMerge.kt). */
object MergeVectors {
  val schema: SyncSchema by lazy { SyncSchema(SyncFiles.schema) }

  fun run(case: SyncVectorCase) {
    val m = MergeCase(case)
    val merger = SyncMerger(schema, m.app) { m.devices[it] }
    m.check(merger.merge(m.peer, m.now, m.clock, m.local, m.held, m.incoming))
  }
}
