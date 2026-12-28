package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.Addresses
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One device in the group's member list (docs/design/sync-design.md 2.3). Only listeners have pins, addresses and a port. */
data class Member(
  val id: String,
  val name: String,
  val kind: String,
  val verifier: String?,
  val pins: List<String>,
  val addresses: List<String>,
  val port: Int?,
  val removed: Boolean,
) {
  /** Where this listener says it can be found. */
  val endpoints: List<Endpoint> get() = if (port == null) emptyList() else addresses.filter(Addresses::isLiteral).map { Endpoint(it, port) }
}

/** The member list, owned by the PC that made the group (its admin), with a version number. */
data class Members(val version: Int, val admin: String, val devices: List<Member>) {
  fun find(id: String): Member? = devices.firstOrNull { it.id == id }

  /** The listeners this phone can sync with: every PC that isn't removed. The admin comes first. */
  val listeners: List<Member> get() = devices.filter { !it.removed && it.kind != "phone" }.sortedBy { if (it.id == admin) 0 else 1 }

  fun toJson(): JsonObject = buildJsonObject {
    put("version", version)
    put("admin", admin)
    putJsonArray("devices") {
      for (d in devices) {
        add(
          buildJsonObject {
            put("id", d.id)
            put("name", d.name)
            put("kind", d.kind)
            put("verifier", d.verifier)
            putJsonArray("pins") { d.pins.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("addresses") { d.addresses.forEach { add(JsonPrimitive(it)) } }
            put("port", d.port)
            put("removed", d.removed)
          }
        )
      }
    }
  }

  companion object {
    fun parse(o: JsonObject): Members =
      Members(
        version = o.int("version") ?: throw ProtocolError("A member list needs a version"),
        admin = o.text("admin") ?: throw ProtocolError("A member list needs its admin"),
        devices =
          (o["devices"] as? JsonArray ?: throw ProtocolError("A member list needs its devices")).map { e ->
            val d = e as? JsonObject ?: throw ProtocolError("A member must be an object")
            Member(
              id = d.text("id") ?: throw ProtocolError("A member needs an id"),
              name = d.text("name") ?: "",
              kind = d.text("kind") ?: "phone",
              verifier = d.text("verifier"),
              pins = d.texts("pins"),
              addresses = d.texts("addresses"),
              port = d.int("port"),
              removed = (d["removed"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
          },
      )
  }
}

/** An answer that doesn't follow the protocol. The session is closed. */
class ProtocolError(message: String) : Exception(message)

/** What the PC said about itself in welcome: whether someone is at it, and which reminders it's showing. */
data class Presence(val inUse: Boolean, val idleSeconds: Long, val showing: List<RingReminder>)

/** A reminder as ring and check name it: its item's uid and the moment it's due. */
data class RingReminder(val item: String, val at: String)

/** The listener's answers, as the phone reads them. */
sealed interface Answer {
  data class Welcome(
    val protocol: Int,
    val schema: Int,
    val device: String,
    val epoch: String,
    val clock: Long,
    val yours: SyncCursor,
    val membersVersion: Int,
    val presence: Presence?,
    val sender: String?,
    val members: Members?,
  ) : Answer

  /** reason is unknown, removed, clocks, update, proof, used or expired. [clock] and [protocol] are the listener's. */
  data class Refused(val reason: String, val clock: Long?, val protocol: Int?) : Answer

  data class Paired(val group: String, val members: Members, val answer: String) : Answer

  data class Took(val through: Long, val merged: Int) : Answer

  /** A page of the listener's changes. [unreadable] counts records in it that couldn't be read, which are skipped. */
  data class Changes(val records: List<SyncRecord>, val through: Long, val more: Boolean, val reset: Boolean, val unreadable: Int = 0) : Answer

  data class Rang(val answer: String, val inUse: Boolean, val idleSeconds: Long) : Answer

  data class Checked(val each: List<String>, val inUse: Boolean) : Answer

  data object Ok : Answer
}

/**
 * The messages of a session (docs/design/sync-design.md 2.5), as sync/vectors/session fixes them. The phone is always the
 * client: it builds these and reads the listener's answers.
 */
object SyncMessages {
  const val PROTOCOL = 1
  const val SCHEMA = 1

  fun hello(device: String, key: ByteArray, epoch: String, clock: Long, yours: SyncCursor?, membersVersion: Int, app: String): JsonObject = buildJsonObject {
    put("type", "hello")
    put("protocol", PROTOCOL)
    put("schema", SCHEMA)
    put("device", device)
    put("key", B64.encode(key))
    put("epoch", epoch)
    put("clock", clock)
    // Nothing merged from the listener yet reads as an empty epoch, so the listener sends its feed from the start.
    put("yours", cursor(yours ?: SyncCursor("", 0)))
    put("members_version", membersVersion)
    put("app", app)
  }

  fun pair(device: String, name: String, verifier: ByteArray, pairingId: ByteArray, proof: ByteArray): JsonObject = buildJsonObject {
    put("type", "pair")
    put("protocol", PROTOCOL)
    put("device", device)
    put("name", name)
    put("kind", "phone")
    put("verifier", B64.encode(verifier))
    put("pairing", B64.encode(pairingId))
    put("proof", B64.encode(proof))
  }

  fun push(records: List<SyncRecord>, through: Long, more: Boolean): JsonObject = buildJsonObject {
    put("type", "push")
    put("records", JsonArray(records.map(SyncJson::toJson)))
    put("through", through)
    put("more", more)
  }

  fun pull(since: SyncCursor, max: Int): JsonObject = buildJsonObject {
    put("type", "pull")
    put("since", since.seq)
    put("epoch", since.epoch)
    put("max", max)
  }

  /**
   * A reminder that's due, with its item's whole record, so the PC can show one it hasn't had yet. [day] is the day
   * the reminder is for, yyyy-MM-dd, which a repeating item or a dose may have moved on from since, and [followUp]
   * whether it's the one Not now or 10 more minutes brought back. Both are left out when the phone doesn't know, and
   * a PC from before them takes no notice (sync/vectors/session/listener.json).
   */
  data class Ringing(val item: String, val at: String, val record: SyncRecord, val day: String? = null, val followUp: Boolean? = null)

  fun ring(reminders: List<Ringing>): JsonObject = buildJsonObject {
    put("type", "ring")
    put(
      "reminders",
      buildJsonArray {
        for (r in reminders) {
          add(
            buildJsonObject {
              put("item", r.item)
              put("at", r.at)
              r.day?.let { put("day", it) }
              r.followUp?.let { put("follow_up", it) }
              put("record", SyncJson.toJson(r.record))
            }
          )
        }
      },
    )
  }

  fun check(reminders: List<RingReminder>): JsonObject = buildJsonObject {
    put("type", "check")
    put(
      "reminders",
      buildJsonArray {
        for (r in reminders) {
          add(
            buildJsonObject {
              put("item", r.item)
              put("at", r.at)
            }
          )
        }
      },
    )
  }

  fun leave(): JsonObject = buildJsonObject { put("type", "leave") }

  fun bye(): JsonObject = buildJsonObject { put("type", "bye") }

  /** The listener's answer, or a [ProtocolError] for anything this phone doesn't expect. */
  fun read(o: JsonObject): Answer =
    when (val type = o.text("type")) {
      "welcome" ->
        Answer.Welcome(
          protocol = o.int("protocol") ?: missing("protocol"),
          schema = o.int("schema") ?: missing("schema"),
          device = o.text("device") ?: missing("device"),
          epoch = o.text("epoch") ?: missing("epoch"),
          clock = o.long("clock") ?: missing("clock"),
          yours = (o["yours"] as? JsonObject)?.let(::readCursor) ?: missing("yours"),
          membersVersion = o.int("members_version") ?: missing("members_version"),
          presence =
            (o["presence"] as? JsonObject)?.let { p ->
              Presence(
                inUse = (p["in_use"] as? JsonPrimitive)?.booleanOrNull ?: false,
                idleSeconds = p.long("idle_seconds") ?: 0,
                showing = (p["showing"] as? JsonArray).orEmpty().map(::readReminder),
              )
            },
          sender = o.text("sender"),
          members = (o["members"] as? JsonObject)?.let(Members::parse),
        )
      "refused" -> Answer.Refused(o.text("reason") ?: missing("reason"), o.long("clock"), o.int("protocol"))
      "paired" -> Answer.Paired(o.text("group") ?: missing("group"), Members.parse(o["members"] as? JsonObject ?: missing("members")), o.text("answer") ?: missing("answer"))
      "took" -> Answer.Took(o.long("through") ?: missing("through"), o.int("merged") ?: missing("merged"))
      "changes" -> {
        // A record that can't be read is skipped, so one bad record can't hold back the rest of the page.
        val list = o["records"] as? JsonArray ?: missing("records")
        val records = list.mapNotNull { r -> runCatching { SyncJson.record(r.jsonObject) }.getOrNull() }
        Answer.Changes(
          records = records,
          through = o.long("through") ?: missing("through"),
          more = (o["more"] as? JsonPrimitive)?.booleanOrNull ?: missing("more"),
          reset = (o["reset"] as? JsonPrimitive)?.booleanOrNull ?: false,
          unreadable = list.size - records.size,
        )
      }
      "ring" -> Answer.Rang(o.text("answer") ?: missing("answer"), (o["in_use"] as? JsonPrimitive)?.booleanOrNull ?: false, o.long("idle_seconds") ?: 0)
      "check" -> Answer.Checked((o["each"] as? JsonArray ?: missing("each")).map { (it as? JsonPrimitive)?.content ?: missing("each") }, (o["in_use"] as? JsonPrimitive)?.booleanOrNull ?: false)
      "ok" -> Answer.Ok
      else -> throw ProtocolError("An answer this phone doesn't know: $type")
    }

  fun cursor(c: SyncCursor): JsonObject = buildJsonObject {
    put("epoch", c.epoch)
    put("seq", c.seq)
  }

  private fun readCursor(o: JsonObject) = SyncCursor(o.text("epoch") ?: missing("epoch"), o.long("seq") ?: missing("seq"))

  private fun readReminder(e: JsonElement): RingReminder {
    val o = e as? JsonObject ?: missing("reminder")
    return RingReminder(o.text("item") ?: missing("item"), o.text("at") ?: missing("at"))
  }

  private fun missing(what: String): Nothing = throw ProtocolError("The answer has no $what")
}

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.longOrNull

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.intOrNull

internal fun JsonObject.texts(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
