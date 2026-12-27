package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.Hlc
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.PairInvite
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The home network in a test: listeners at made-up addresses (192.0.2.0/24, kept for documentation), and the one
 * [connector] the phone opens them with. It hands the phone the listener's certificate fingerprint as TLS would, and
 * refuses with [PinMismatch] before anything is sent when it isn't pinned, as PinnedTls and NwConnector do.
 */
class FakeNetwork {
  private val lock = syncLock()
  private val listeners = ArrayList<FakeListener>()
  private var opened = 0

  /** Every connection the phone asked for, answered or not. */
  val opens: Int get() = lock.locked { opened }

  fun add(listener: FakeListener) = lock.locked { listeners += listener }

  /** The iPhone with Local Network off for Waypoint: every connection is refused by the phone itself. */
  var localNetworkOff = false
    get() = lock.locked { field }
    set(value) = lock.locked { field = value }

  val connector = Connector { endpoint, pins, seen ->
    lock.locked { opened++ }
    if (localNetworkOff) throw LocalNetworkDenied()
    val listener = lock.locked { listeners.firstOrNull { it.endpoint == endpoint && !it.closed } } ?: throw ConnectionError("Nothing answers at $endpoint")
    listener.connections.increment()
    // Something takes the connection and never finishes the handshake.
    if (listener.silent) awaitCancellation()
    seen(listener.fingerprint)
    if (pins.none { PairCrypto.same(it, listener.fingerprint) }) throw PinMismatch()
    listener.handshakes.increment()
    listener.session()
  }
}

/** A thread-safe count. */
class Counter {
  private val lock = syncLock()
  private var n = 0

  fun increment() = lock.locked { n++ }

  fun get(): Int = lock.locked { n }
}

/**
 * A stand-in for the PC's listener, for tests: the listener's side of sync/vectors/session/listener.json kept just far
 * enough to pair, log in, push, pull, leave, ring and check. Not the real thing: the PC's own listener is checked by
 * its own tests on the same vectors. Every value is made up.
 */
class FakeListener(val fingerprint: ByteArray, val endpoint: Endpoint = Endpoint("192.0.2.10", 5281)) {
  class Pairing(val id: ByteArray, val key: ByteArray, val group: ByteArray, val expires: Long, var used: Boolean = false, var wrong: Int = 0, var pairedWith: Pair<String, String>? = null)

  class FeedEntry(val seq: Long, val via: String?, val record: SyncRecord)

  private val lock = syncLock()

  @Volatile var device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  @Volatile var name = "Desk PC"
  @Volatile var group: ByteArray = PairCrypto.unhex("101112131415161718191a1b1c1d1e1f")
  @Volatile var epoch = "QEFCQ0RFRkdISUpLTE1OTw"
  @Volatile var nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
  @Volatile var members: Members = Members(3, device, listOf(Member(device, name, "pc", null, listOf(B64.encode(fingerprint)), listOf(endpoint.address), endpoint.port, false)))
  @Volatile var pairing: Pairing? = null
  @Volatile var closed = false

  /** How many answers to pair get lost on the way: the listener takes the code, and the connection breaks before the phone hears. */
  @Volatile var losePairedAnswers = 0

  /** As a PC from before a phone could ask again: a used code is refused whoever asks. */
  @Volatile var answersPairAgain = true

  /** The connection breaks in place of the answer to this pull, counted from 1 over every session, once. */
  @Volatile var cutAtPull: Int? = null
  private var pulls = 0

  /** Takes connections and never says a word, not even the handshake. */
  @Volatile var silent = false
  private val feed = ArrayList<FeedEntry>()
  private val cursors = HashMap<String, SyncCursor>()

  /** Every record the phone pushed, once its last page was in. */
  val merged = ArrayList<SyncRecord>()

  /** Every message the listener got, in order. */
  val heard = ArrayList<JsonObject>()
  val connections = Counter()
  val handshakes = Counter()

  /** The PC's presence for ring and check (docs/design/sync-design.md 3): in use is under 120 seconds idle and not locked. */
  @Volatile var idleSeconds = 12L
  @Volatile var locked = false

  /** Cards the PC shows, and those answered on it. Ring adds to [showing] while the PC is in use. */
  val showing = ArrayList<RingReminder>()
  val answered = ArrayList<RingReminder>()

  /** How long the listener waits before answering ring or check, to stand in for a PC that's slow or stuck. */
  @Volatile var answerDelayMs = 0L
  val inUse: Boolean get() = idleSeconds < 120 && !locked

  /** Shows a pairing code for the next 10 minutes. A typed code passes an empty [group]. */
  fun showCode(id: ByteArray, key: ByteArray, group: ByteArray = this.group) {
    pairing = Pairing(id, key, group, nowMs() / 1000 + 600)
  }

  fun invite(id: ByteArray, key: ByteArray): PairInvite =
    PairInvite(1, group, device, name, fingerprint, key, id, listOf(endpoint.address), endpoint.port, nowMs() / 1000 + 600).also { showCode(id, key) }

  fun addToFeed(record: SyncRecord, via: String? = null) = lock.locked { feed += FeedEntry((feed.maxOfOrNull { it.seq } ?: 0) + 1, via, record) }

  /** The PC put a backup in place of a damaged database: a new epoch, nothing it had, and no cursors. */
  fun startOver(epoch: String) = lock.locked {
    this.epoch = epoch
    feed.clear()
    cursors.clear()
    merged.clear()
  }

  fun heardTypes(): List<String?> = lock.locked { heard.map { it.text("type") } }

  fun close() {
    closed = true
  }

  /** One connection's worth of the listener: it answers each message as it comes, and closes when the session ends. */
  fun session(): MessageChannel =
    object : MessageChannel {
      private var who: String? = null
      private var peerEpoch = ""
      private val staged = ArrayList<SyncRecord>()
      private val answers = ArrayDeque<JsonObject>()
      private var delayNext = 0L
      private var ended = false

      override suspend fun send(message: JsonObject) {
        if (ended || closed) throw ConnectionError("The listener closed the connection")
        lock.locked { heard += message }
        if (!handle(message)) ended = true
      }

      override suspend fun receive(): JsonObject? {
        if (delayNext > 0) delay(delayNext.milliseconds).also { delayNext = 0 }
        return answers.removeFirstOrNull()
      }

      override fun close() {
        ended = true
      }

      private fun answer(o: JsonObject) {
        answers += o
      }

      /** Answers [m], and says whether the connection stays open. */
      private fun handle(m: JsonObject): Boolean {
        val type = m.text("type")
        val who = who
        if (who == null) {
          return when (type) {
            "pair" -> pair(m)
            "hello" -> hello(m)?.also { this.who = it; peerEpoch = m.text("epoch")!! } != null
            else -> false
          }
        }
        return when (type) {
          "push" -> {
            staged += (m["records"] as JsonArray).map { SyncJson.record(it.jsonObject) }
            val more = (m["more"] as JsonPrimitive).content == "true"
            val through = m.long("through")!!
            var count = 0
            if (!more) {
              // As the PC's merge: one record stamped more than a day past its clock and nothing is taken.
              val now = nowMs()
              val stamps = staged.flatMap { r -> listOfNotNull(r.born, r.gone) + r.groups.values.flatMap { listOfNotNull(it.stamp, it.base) } }
              if (stamps.any { Hlc.ahead(it, now) }) {
                staged.clear()
                refuse("clocks", mapOf("clock" to JsonPrimitive(now)))
                return true
              }
              lock.locked {
                merged += staged
                cursors[who] = SyncCursor(peerEpoch, through)
              }
              count = staged.size
              staged.clear()
            }
            answer(
              buildJsonObject {
                put("type", "took")
                put("through", through)
                put("merged", count)
              }
            )
            true
          }
          "pull" -> {
            if (lock.locked { ++pulls } == cutAtPull) {
              cutAtPull = null
              return false
            }
            val reset = m.text("epoch") != epoch
            val since = if (reset) 0 else m.long("since")!!
            val max = m.long("max")!!.toInt()
            val out = ArrayList<SyncRecord>()
            var through = since
            var more = false
            for (e in lock.locked { feed.sortedBy { it.seq } }.filter { it.seq > since }) {
              if (out.size >= max) {
                more = true
                break
              }
              through = e.seq
              if (e.via == who) continue
              out += e.record
            }
            answer(
              buildJsonObject {
                put("type", "changes")
                put("records", JsonArray(out.map(SyncJson::toJson)))
                put("through", through)
                put("more", more)
                put("reset", reset)
              }
            )
            true
          }
          "leave" -> {
            members = members.copy(version = members.version + 1, devices = members.devices.map { if (it.id == who) it.copy(removed = true, verifier = null) else it })
            answer(buildJsonObject { put("type", "ok") })
            true
          }
          "ring" -> {
            delayNext = answerDelayMs
            val asked = (m["reminders"] as JsonArray).map { RingReminder(it.jsonObject.text("item")!!, it.jsonObject.text("at")!!) }
            val here = inUse
            if (here) lock.locked { showing.addAll(asked.filter { it !in showing }) }
            answer(
              buildJsonObject {
                put("type", "ring")
                put("answer", if (here) "pc" else "phone")
                put("in_use", here)
                put("idle_seconds", idleSeconds)
              }
            )
            true
          }
          "check" -> {
            delayNext = answerDelayMs
            val asked = (m["reminders"] as JsonArray).map { RingReminder(it.jsonObject.text("item")!!, it.jsonObject.text("at")!!) }
            answer(
              buildJsonObject {
                put("type", "check")
                put("each", JsonArray(asked.map { JsonPrimitive(if (it in answered) "answered" else if (it in showing) "showing" else "not_showing") }))
                put("in_use", inUse)
              }
            )
            true
          }
          else -> false
        }
      }

      private fun refuse(reason: String, extra: Map<String, JsonPrimitive> = emptyMap()) {
        answer(JsonObject(mapOf("type" to JsonPrimitive("refused"), "reason" to JsonPrimitive(reason)) + extra))
      }

      private fun pair(m: JsonObject): Boolean {
        val code = pairing
        val id = B64.decode(m.text("pairing") ?: "")
        val device = m.text("device")!!
        val verifier = B64.decode(m.text("verifier")!!)!!
        // The phone the code paired may ask again with the same key, as the PC allows (docs/design/sync-design.md 2.3).
        val again = code != null && code.used && answersPairAgain && code.pairedWith == device to B64.encode(verifier)
        if (code == null || id == null || !PairCrypto.same(id, code.id) || (code.used && !again)) return refuse("used").let { false }
        if (nowMs() / 1000 >= code.expires) return refuse("expired").let { false }
        val expected = PairCrypto.phoneProof(code.key, code.id, code.group, fingerprint, device, verifier)
        if (!PairCrypto.same(expected, B64.decode(m.text("proof")!!) ?: ByteArray(0))) {
          if (!code.used) code.wrong++
          if (code.wrong >= 5) code.used = true
          refuse("proof")
          return false
        }
        code.used = true
        code.pairedWith = device to B64.encode(verifier)
        if (!again) members = members.copy(version = members.version + 1, devices = members.devices.filter { it.id != device } + Member(device, m.text("name")!!, "phone", B64.encode(verifier), emptyList(), emptyList(), null, false))
        if (losePairedAnswers > 0) {
          losePairedAnswers--
          return false
        }
        answer(
          buildJsonObject {
            put("type", "paired")
            put("group", B64.encode(group))
            put("members", members.toJson())
            put("answer", B64.encode(PairCrypto.pcAnswer(code.key, code.id, code.group, fingerprint, device, verifier)))
          }
        )
        return true
      }

      private fun hello(m: JsonObject): String? {
        val device = m.text("device")!!
        val member = members.find(device)
        val key = B64.decode(m.text("key") ?: "") ?: ByteArray(0)
        if (member != null && member.removed) return refuse("removed").let { null }
        if (member?.verifier == null || !PairCrypto.same(B64.decode(member.verifier)!!, PairCrypto.verifier(key))) return refuse("unknown").let { null }
        if (m.long("protocol") != 1L) return refuse("update", mapOf("protocol" to JsonPrimitive(1))).let { null }
        val now = nowMs()
        if (abs(m.long("clock")!! - now) > 24L * 3600 * 1000) return refuse("clocks", mapOf("clock" to JsonPrimitive(now))).let { null }
        // As the PC: a phone whose feed has started over is offered again what it sent here.
        lock.locked {
          if (cursors[device]?.let { it.epoch != m.text("epoch") } == true) {
            for (i in feed.indices) if (feed[i].via == device) feed[i] = FeedEntry(feed[i].seq, null, feed[i].record)
          }
        }
        val yours = lock.locked { cursors[device] }?.takeIf { it.epoch == m.text("epoch") } ?: SyncCursor(m.text("epoch")!!, 0)
        answer(
          buildJsonObject {
            put("type", "welcome")
            put("protocol", 1)
            put("schema", 1)
            put("device", this@FakeListener.device)
            put("epoch", epoch)
            put("clock", now)
            put("yours", SyncMessages.cursor(yours))
            put("members_version", members.version)
            put(
              "presence",
              buildJsonObject {
                put("in_use", inUse)
                put("idle_seconds", idleSeconds)
                put("showing", JsonArray(lock.locked { showing.toList() }.map { r -> buildJsonObject { put("item", r.item); put("at", r.at) } }))
              },
            )
            put("sender", this@FakeListener.device)
            if (m.long("members_version")?.toInt() != members.version) put("members", members.toJson())
          }
        )
        return device
      }
    }

  private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.longOrNull

  companion object {
    /** A made-up certificate's fingerprint: the listener's own, or a stranger's. */
    fun fingerprintOf(seed: String): ByteArray = PairCrypto.sha256("made-up certificate $seed".encodeToByteArray())
  }
}
