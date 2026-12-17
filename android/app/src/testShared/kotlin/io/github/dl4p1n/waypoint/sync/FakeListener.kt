package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.Member
import io.github.dl4p1n.waypoint.sync.engine.Members
import io.github.dl4p1n.waypoint.sync.engine.MessageChannel
import io.github.dl4p1n.waypoint.sync.engine.RingReminder
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * A stand-in for the PC's listener (T2), for tests: TLS with a made-up certificate, and the listener's side of
 * sync/vectors/session/listener.json kept just far enough to pair, log in, push, pull and leave. Not the real thing:
 * the PC's own listener is checked by its own tests on the same vectors.
 */
class FakeListener(keystore: InputStream, password: String = "made-up-test-only", port: Int = 0) : Closeable {
  class Pairing(val id: ByteArray, val key: ByteArray, val group: ByteArray, val expires: Long, var used: Boolean = false, var wrong: Int = 0)

  class FeedEntry(val seq: Long, val via: String?, val record: SyncRecord)

  @Volatile var device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  @Volatile var name = "Desk PC"
  @Volatile var group: ByteArray = PairCrypto.unhex("101112131415161718191a1b1c1d1e1f")
  @Volatile var epoch = "QEFCQ0RFRkdISUpLTE1OTw"
  @Volatile var nowMs: () -> Long = System::currentTimeMillis
  @Volatile var members: Members
  @Volatile var pairing: Pairing? = null
  val feed = CopyOnWriteArrayList<FeedEntry>()
  val cursors = java.util.concurrent.ConcurrentHashMap<String, SyncCursor>()
  /** Every record the phone pushed, once its last page was in. */
  val merged = CopyOnWriteArrayList<SyncRecord>()
  /** Every message the listener got, in order. */
  val heard = CopyOnWriteArrayList<JsonObject>()
  val connections = AtomicInteger()
  val handshakes = AtomicInteger()

  /** The PC's presence for ring and check (docs/design/sync-design.md 3): in use is under 120 seconds idle and not locked. */
  @Volatile var idleSeconds = 12L
  @Volatile var locked = false
  /** Cards the PC shows, and those answered on it. Ring adds to [showing] while the PC is in use. */
  val showing = CopyOnWriteArrayList<RingReminder>()
  val answered = CopyOnWriteArrayList<RingReminder>()
  /** How long the listener waits before answering ring or check, to stand in for a PC that's slow or stuck. */
  @Volatile var answerDelayMs = 0L
  val inUse: Boolean get() = idleSeconds < 120 && !locked

  val fingerprint: ByteArray
  private val server: SSLServerSocket
  val port: Int get() = server.localPort

  init {
    val store = KeyStore.getInstance("PKCS12").apply { load(keystore, password.toCharArray()) }
    val alias = store.aliases().toList().first()
    fingerprint = PairCrypto.fingerprint((store.getCertificate(alias) as X509Certificate).encoded)
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password.toCharArray()) }
    val context = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    server = context.serverSocketFactory.createServerSocket(port, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
    members =
      Members(
        3,
        device,
        listOf(Member(device, name, "pc", null, listOf(B64.encode(fingerprint)), listOf("127.0.0.1"), port, false)),
      )
    thread(isDaemon = true, name = "fake-listener") { acceptLoop() }
  }

  /** Shows a pairing code for the next 10 minutes. A typed code passes an empty [group]. */
  fun showCode(id: ByteArray, key: ByteArray, group: ByteArray = this.group) {
    pairing = Pairing(id, key, group, nowMs() / 1000 + 600)
  }

  fun invite(id: ByteArray, key: ByteArray): PairInvite =
    PairInvite(1, group, device, name, fingerprint, key, id, listOf("127.0.0.1"), port, nowMs() / 1000 + 600).also { showCode(id, key) }

  /** Lets a phone log in that paired some other time: its device id and key, as the member list would have them. */
  fun know(device: String, key: ByteArray, name: String = "Test phone") {
    members = members.copy(version = members.version + 1, devices = members.devices.filter { it.id != device } + Member(device, name, "phone", B64.encode(PairCrypto.verifier(key)), emptyList(), emptyList(), null, false))
  }

  fun addToFeed(record: SyncRecord, via: String? = null) {
    feed += FeedEntry((feed.maxOfOrNull { it.seq } ?: 0) + 1, via, record)
  }

  private fun acceptLoop() {
    while (!server.isClosed) {
      val socket = runCatching { server.accept() }.getOrNull() ?: break
      connections.incrementAndGet()
      thread(isDaemon = true) { runCatching { serve(socket as SSLSocket) }; runCatching { socket.close() } }
    }
  }

  private fun serve(socket: SSLSocket) = runBlocking {
    socket.soTimeout = 10_000
    socket.startHandshake()
    handshakes.incrementAndGet()
    val channel = SocketChannel(socket)
    serve(channel)
  }

  private suspend fun serve(channel: MessageChannel) {
    var who: String? = null
    var peerEpoch = ""
    val staged = ArrayList<SyncRecord>()
    while (true) {
      val m = channel.receive() ?: return
      heard += m
      val type = m.text("type")
      if (who == null) {
        when (type) {
          "pair" -> if (!pair(channel, m)) return
          "hello" -> {
            who = hello(channel, m) ?: return
            peerEpoch = m.text("epoch")!!
          }
          else -> return
        }
        continue
      }
      when (type) {
        "push" -> {
          val records = (m["records"] as JsonArray).map { SyncJson.record(it.jsonObject) }
          staged += records
          val more = (m["more"] as JsonPrimitive).content == "true"
          val through = m.long("through")!!
          var count = 0
          if (!more) {
            merged += staged
            count = staged.size
            staged.clear()
            cursors[who] = SyncCursor(peerEpoch, through)
          }
          channel.send(buildJsonObject {
            put("type", "took")
            put("through", through)
            put("merged", count)
          })
        }
        "pull" -> {
          val reset = m.text("epoch") != epoch
          val since = if (reset) 0 else m.long("since")!!
          val max = m.long("max")!!.toInt()
          val out = ArrayList<SyncRecord>()
          var through = since
          var more = false
          for (e in feed.sortedBy { it.seq }.filter { it.seq > since }) {
            if (out.size >= max) {
              more = true
              break
            }
            through = e.seq
            if (e.via == who) continue
            out += e.record
          }
          channel.send(buildJsonObject {
            put("type", "changes")
            put("records", JsonArray(out.map(SyncJson::toJson)))
            put("through", through)
            put("more", more)
            put("reset", reset)
          })
        }
        "leave" -> {
          members = members.copy(version = members.version + 1, devices = members.devices.map { if (it.id == who) it.copy(removed = true, verifier = null) else it })
          channel.send(buildJsonObject { put("type", "ok") })
        }
        "ring" -> {
          if (answerDelayMs > 0) Thread.sleep(answerDelayMs)
          val asked = (m["reminders"] as JsonArray).map { RingReminder(it.jsonObject.text("item")!!, it.jsonObject.text("at")!!) }
          val here = inUse
          if (here) showing.addAll(asked.filter { it !in showing })
          channel.send(buildJsonObject {
            put("type", "ring")
            put("answer", if (here) "pc" else "phone")
            put("in_use", here)
            put("idle_seconds", idleSeconds)
          })
        }
        "check" -> {
          if (answerDelayMs > 0) Thread.sleep(answerDelayMs)
          val asked = (m["reminders"] as JsonArray).map { RingReminder(it.jsonObject.text("item")!!, it.jsonObject.text("at")!!) }
          channel.send(buildJsonObject {
            put("type", "check")
            put("each", JsonArray(asked.map { JsonPrimitive(if (it in answered) "answered" else if (it in showing) "showing" else "not_showing") }))
            put("in_use", inUse)
          })
        }
        "bye" -> return
        else -> return
      }
    }
  }

  private suspend fun refuse(channel: MessageChannel, reason: String, extra: JsonObject.() -> JsonObject = { this }) {
    channel.send(buildJsonObject {
      put("type", "refused")
      put("reason", reason)
    }.extra())
  }

  private suspend fun pair(channel: MessageChannel, m: JsonObject): Boolean {
    val code = pairing
    val id = B64.decode(m.text("pairing") ?: "")
    if (code == null || id == null || !PairCrypto.same(id, code.id) || code.used) return refuse(channel, "used").let { false }
    if (nowMs() / 1000 >= code.expires) return refuse(channel, "expired").let { false }
    val device = m.text("device")!!
    val verifier = B64.decode(m.text("verifier")!!)!!
    val expected = PairCrypto.phoneProof(code.key, code.id, code.group, fingerprint, device, verifier)
    if (!PairCrypto.same(expected, B64.decode(m.text("proof")!!) ?: ByteArray(0))) {
      code.wrong++
      if (code.wrong >= 5) code.used = true
      refuse(channel, "proof")
      return false
    }
    code.used = true
    members = members.copy(version = members.version + 1, devices = members.devices.filter { it.id != device } + Member(device, m.text("name")!!, "phone", B64.encode(verifier), emptyList(), emptyList(), null, false))
    channel.send(buildJsonObject {
      put("type", "paired")
      put("group", B64.encode(group))
      put("members", members.toJson())
      put("answer", B64.encode(PairCrypto.pcAnswer(code.key, code.id, code.group, fingerprint, device, verifier)))
    })
    return true
  }

  private suspend fun hello(channel: MessageChannel, m: JsonObject): String? {
    val device = m.text("device")!!
    val member = members.find(device)
    val key = B64.decode(m.text("key") ?: "") ?: ByteArray(0)
    if (member != null && member.removed) return refuse(channel, "removed").let { null }
    val verifier = member?.verifier
    if (verifier == null || !PairCrypto.same(B64.decode(verifier)!!, PairCrypto.verifier(key))) return refuse(channel, "unknown").let { null }
    if (m.long("protocol") != 1L) return refuse(channel, "update") { JsonObject(this + ("protocol" to JsonPrimitive(1))) }.let { null }
    val now = nowMs()
    if (abs(m.long("clock")!! - now) > 24L * 3600 * 1000) return refuse(channel, "clocks") { JsonObject(this + ("clock" to JsonPrimitive(now))) }.let { null }
    val yours = cursors[device]?.takeIf { it.epoch == m.text("epoch") } ?: SyncCursor(m.text("epoch")!!, 0)
    channel.send(buildJsonObject {
      put("type", "welcome")
      put("protocol", 1)
      put("schema", 1)
      put("device", this@FakeListener.device)
      put("epoch", epoch)
      put("clock", now)
      put("yours", SyncMessages.cursor(yours))
      put("members_version", members.version)
      put("presence", buildJsonObject {
        put("in_use", inUse)
        put("idle_seconds", idleSeconds)
        put("showing", JsonArray(showing.map { r -> buildJsonObject { put("item", r.item); put("at", r.at) } }))
      })
      put("sender", this@FakeListener.device)
      if (m.long("members_version")?.toInt() != members.version) put("members", members.toJson())
    })
    return device
  }

  override fun close() {
    runCatching { server.close() }
  }

  companion object {
    /** A raw socket to the listener's port, for tests that need to see a plain connection. */
    fun plain(port: Int): Socket = Socket("127.0.0.1", port)
  }
}

/** Reading a message's values, for the tests' listener. */
fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.longOrNull

fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.intOrNull
