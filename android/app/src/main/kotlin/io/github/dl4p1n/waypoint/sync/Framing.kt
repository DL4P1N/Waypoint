package io.github.dl4p1n.waypoint.sync

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Messages on the wire (docs/sync-design.md 2.1): a 4-byte big-endian length, then that many bytes of UTF-8 JSON, an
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
    val body = json.toByteArray(Charsets.UTF_8)
    require(body.size <= MAX_BYTES) { "A message can be at most $MAX_BYTES bytes" }
    return ByteBuffer.allocate(4 + body.size).putInt(body.size).put(body).array()
  }

  fun encode(message: JsonObject): ByteArray = encode(strict.encodeToString(JsonElement.serializer(), message))

  /** One message's bytes as a JSON object with a text type, or why they aren't one. */
  fun decode(body: ByteArray): Pair<JsonObject?, End?> {
    val text =
      try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString()
      } catch (_: CharacterCodingException) {
        return null to End.BAD_TEXT
      }
    val element = runCatching { strict.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null to End.BAD_JSON
    val type = element["type"] as? JsonPrimitive
    if (type == null || !type.isString) return null to End.NO_TYPE
    return element to null
  }

  /** Every whole message in [bytes], in order, and why reading stopped. */
  fun readAll(bytes: ByteArray): Pair<List<JsonObject>, End> {
    val reader = FrameReader(ByteArrayInputStream(bytes))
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
class FrameError(val end: Framing.End) : IOException("The message stream stopped: ${end.wire}")

/** Reads one framed message at a time. */
class FrameReader(private val input: InputStream) {
  /** The next message, or null when the stream ends cleanly between messages. */
  fun next(): JsonObject? {
    val head = ByteArray(4)
    val got = readFully(head)
    if (got == 0) return null
    if (got < 4) throw FrameError(Framing.End.INCOMPLETE)
    val length = ByteBuffer.wrap(head).int.toLong() and 0xffffffffL
    if (length > Framing.MAX_BYTES) throw FrameError(Framing.End.TOO_LONG)
    val body = ByteArray(length.toInt())
    if (readFully(body) < body.size) throw FrameError(Framing.End.INCOMPLETE)
    val (message, end) = Framing.decode(body)
    return message ?: throw FrameError(end!!)
  }

  private fun readFully(into: ByteArray): Int {
    var at = 0
    while (at < into.size) {
      val n =
        try {
          input.read(into, at, into.size - at)
        } catch (_: EOFException) {
          -1
        }
      if (n < 0) break
      at += n
    }
    return at
  }
}

/** Writes framed messages. */
class FrameWriter(private val output: OutputStream) {
  fun send(message: JsonObject) {
    output.write(Framing.encode(message))
    output.flush()
  }
}
