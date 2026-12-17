package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Messages on the wire (docs/design/sync-design.md 2.1): a 4-byte big-endian length, then that many bytes of UTF-8 JSON, an
 * object with a text type. At most 8 MiB. Every message is length-checked before anything is read.
 */
object Framing {
  const val MAX_BYTES = 8 * 1024 * 1024

  /** Why reading stopped. Anything but [CLEAN] or [INCOMPLETE] closes the session. */
  enum class End(val wire: String) {
    CLEAN("clean"),
    INCOMPLETE("incomplete"),
    TOO_LONG("tooLong"),
    BAD_TEXT("badText"),
    BAD_JSON("badJson"),
    NO_TYPE("noType"),
  }

  private val strict = Json { isLenient = false }

  /** The exact bytes for a message's JSON text. */
  fun encode(json: String): ByteArray {
    val body = json.encodeToByteArray()
    require(body.size <= MAX_BYTES) { "A message can be at most $MAX_BYTES bytes" }
    val out = ByteArray(4 + body.size)
    for ((i, shift) in intArrayOf(24, 16, 8, 0).withIndex()) out[i] = (body.size ushr shift).toByte()
    body.copyInto(out, 4)
    return out
  }

  fun encode(message: JsonObject): ByteArray = encode(strict.encodeToString(JsonElement.serializer(), message))

  /** The length a 4-byte head announces, as an unsigned number. */
  fun length(head: ByteArray): Long = head.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }

  /** One message's bytes as a JSON object with a text type, or why they aren't one. */
  fun decode(body: ByteArray): Pair<JsonObject?, End?> {
    val text =
      try {
        body.decodeToString(throwOnInvalidSequence = true)
      } catch (_: CharacterCodingException) {
        return null to End.BAD_TEXT
      }
    val element = runCatching { strict.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null to End.BAD_JSON
    val type = element["type"] as? JsonPrimitive
    if (type == null || !type.isString) return null to End.NO_TYPE
    return element to null
  }

  /** Every whole message in [bytes], in order, and why reading stopped. */
  suspend fun readAll(bytes: ByteArray): Pair<List<JsonObject>, End> {
    var at = 0
    val reader =
      FrameReader { max ->
        if (at >= bytes.size) null else bytes.copyOfRange(at, minOf(bytes.size, at + max)).also { at += it.size }
      }
    val messages = ArrayList<JsonObject>()
    while (true) {
      try {
        messages += reader.next() ?: return messages to End.CLEAN
      } catch (e: FrameError) {
        return messages to e.end
      }
    }
  }
}

/** Reading stopped for [end], which isn't a clean end between messages. */
class FrameError(val end: Framing.End) : ConnectionError("The message stream stopped: ${end.wire}")

/** Bytes as they come off a connection: up to [max] at a time, at least one, or null once the stream has ended. */
fun interface ByteSource {
  suspend fun read(max: Int): ByteArray?
}

/** Reads one framed message at a time. */
class FrameReader(private val source: ByteSource) {
  /** The next message, or null when the stream ends cleanly between messages. */
  suspend fun next(): JsonObject? {
    val head = ByteArray(4)
    val got = readFully(head)
    if (got == 0) return null
    if (got < 4) throw FrameError(Framing.End.INCOMPLETE)
    val length = Framing.length(head)
    if (length > Framing.MAX_BYTES) throw FrameError(Framing.End.TOO_LONG)
    val body = ByteArray(length.toInt())
    if (readFully(body) < body.size) throw FrameError(Framing.End.INCOMPLETE)
    val (message, end) = Framing.decode(body)
    return message ?: throw FrameError(end!!)
  }

  private suspend fun readFully(into: ByteArray): Int {
    var at = 0
    while (at < into.size) {
      val chunk = source.read(into.size - at) ?: break
      if (chunk.isEmpty()) continue
      chunk.copyInto(into, at, 0, minOf(chunk.size, into.size - at))
      at += minOf(chunk.size, into.size - at)
    }
    return at
  }
}
