package io.github.dl4p1n.waypoint.data.sync

import io.github.dl4p1n.waypoint.core.crypto.Sha256
import io.github.dl4p1n.waypoint.core.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A value on the wire that its type in sync/schema.json doesn't allow. The record isn't taken in. */
class WireError(message: String) : IllegalArgumentException(message)

/** Records as JSON on the wire (docs/design/sync-design.md 1.2), and the few values both apps work out the same way. */
object SyncJson {
  val json = Json { encodeDefaults = true }

  fun record(o: JsonObject): SyncRecord {
    val groups =
      (o["g"] as? JsonObject).orEmpty().mapValues { (name, g) ->
        val group = g.jsonObject
        val value = group["v"] as? JsonObject ?: throw WireError("Group $name has no values")
        SyncGroup(group.text("s") ?: throw WireError("Group $name has no stamp"), group.text("b"), value)
      }
    return SyncRecord(o.text("t")!!, o.text("u")!!, o.text("born")!!, o.text("gone"), if (o.text("gone") != null) emptyMap() else groups)
  }

  fun toJson(r: SyncRecord): JsonObject = buildJsonObject {
    put("t", r.table)
    put("u", r.uid)
    put("born", r.born)
    put("gone", r.gone)
    if (r.gone == null) {
      put(
        "g",
        JsonObject(
          r.groups.mapValues { (_, g) ->
            buildJsonObject {
              put("s", g.stamp)
              if (g.base != null) put("b", g.base)
              put("v", g.value)
            }
          }
        ),
      )
    }
  }

  fun text(r: SyncRecord): String = json.encodeToString(JsonElement.serializer(), toJson(r))

  fun parse(text: String): SyncRecord = record(Json.parseToJsonElement(text).jsonObject)

  /** Every stamp a record carries: its birth, its delete, and each group's stamp. */
  fun stamps(r: SyncRecord): List<String> = listOfNotNull(r.born, r.gone) + r.groups.values.map { it.stamp }

  /** The newest stamp of anything in a record. */
  fun newest(r: SyncRecord): String = stamps(r).max()

  /**
   * The uid of a note's copy (2.7 rule 6), the same on every device: the first 16 bytes of
   * SHA-256(fields("waypoint note copy v1", note uid, losing stamp)) as a version 8 UUID.
   */
  fun noteCopyUid(noteUid: String, losingStamp: String): String {
    val bytes = Sha256.digest(fields("waypoint note copy v1", noteUid, losingStamp)).copyOf(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x80).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.toHex()
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
  }

  /** Each part as a 4-byte big-endian length, then its UTF-8 bytes. */
  fun fields(vararg parts: String): ByteArray {
    val encoded = parts.map { it.encodeToByteArray() }
    val out = ByteArray(encoded.sumOf { it.size + 4 })
    var at = 0
    for (part in encoded) {
      for (shift in intArrayOf(24, 16, 8, 0)) out[at++] = (part.size ushr shift).toByte()
      part.copyInto(out, at)
      at += part.size
    }
    return out
  }

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
