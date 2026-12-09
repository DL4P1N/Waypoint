package io.github.dl4p1n.waypoint.sync

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * What the PC's pairing QR says (docs/sync-design.md 2.3): the group, the PC's device id and name, its certificate's
 * fingerprint, the one-time pairing key and id, where to find it, and when the code runs out (unix seconds).
 */
class PairInvite(
  val version: Int,
  val group: ByteArray,
  val device: String,
  val name: String,
  val fingerprint: ByteArray,
  val key: ByteArray,
  val id: ByteArray,
  val addresses: List<String>,
  val port: Int,
  val expires: Long,
)

/** Reading a code: the invite, or why it can't be used. */
sealed interface PairRead {
  data class Ok(val invite: PairInvite) : PairRead

  /** "malformed", "update" (a version this app doesn't know) or "expired", as sync/vectors/qr.json names them. */
  data class Problem(val reason: String) : PairRead
}

/** The pairing QR, waypoint://pair?v=1&g=...&e=..., read and written as sync/vectors/qr.json fixes it. */
object PairCode {
  const val PREFIX = "waypoint://pair?"
  private val DEVICE = Regex("^[0-9a-f]{32}$")
  private val DIGITS = Regex("^[0-9]+$")
  private val KEYS = setOf("v", "g", "d", "n", "f", "k", "i", "a", "p", "e")

  fun format(invite: PairInvite): String =
    PREFIX +
      listOf(
          "v" to invite.version.toString(),
          "g" to B64.encode(invite.group),
          "d" to invite.device,
          "n" to percentEncode(invite.name),
          "f" to B64.encode(invite.fingerprint),
          "k" to B64.encode(invite.key),
          "i" to B64.encode(invite.id),
          "a" to invite.addresses.joinToString(","),
          "p" to invite.port.toString(),
          "e" to invite.expires.toString(),
        )
        .joinToString("&") { (k, v) -> "$k=$v" }

  fun parse(text: String, nowSeconds: Long): PairRead {
    val malformed = PairRead.Problem("malformed")
    if (!text.startsWith(PREFIX)) return malformed
    val values = HashMap<String, String>()
    for (part in text.removePrefix(PREFIX).split('&')) {
      val eq = part.indexOf('=')
      if (eq <= 0) return malformed
      val key = part.substring(0, eq)
      if (key !in KEYS) continue
      if (key in values) return malformed
      values[key] = part.substring(eq + 1)
    }
    if (values.keys != KEYS || values.values.any { it.isEmpty() }) return malformed
    val version = values.getValue("v").takeIf { DIGITS.matches(it) && it.length < 6 }?.toInt() ?: return malformed
    if (version != 1) return PairRead.Problem("update")
    val group = B64.decode(values.getValue("g"), 16) ?: return malformed
    val device = values.getValue("d").takeIf { DEVICE.matches(it) } ?: return malformed
    val name = percentDecode(values.getValue("n"))?.takeIf { it.isNotBlank() } ?: return malformed
    val fingerprint = B64.decode(values.getValue("f"), 32) ?: return malformed
    val key = B64.decode(values.getValue("k"), 32) ?: return malformed
    val id = B64.decode(values.getValue("i"), 8) ?: return malformed
    val addresses = values.getValue("a").split(',')
    if (addresses.any { !Addresses.isLiteral(it) }) return malformed
    val port = values.getValue("p").takeIf { DIGITS.matches(it) && it.length <= 5 }?.toInt()?.takeIf { it in 1..65535 } ?: return malformed
    val expires = values.getValue("e").takeIf { DIGITS.matches(it) && it.length <= 18 }?.toLong() ?: return malformed
    if (nowSeconds >= expires) return PairRead.Problem("expired")
    return PairRead.Ok(PairInvite(version, group, device, name, fingerprint, key, id, addresses, port, expires))
  }

  /** UTF-8, with only A-Z a-z 0-9 - . _ ~ left as they are, and %XX in upper case for the rest. */
  fun percentEncode(text: String): String = buildString {
    for (b in text.toByteArray(Charsets.UTF_8)) {
      val c = b.toInt() and 0xff
      if (c.toChar().isLetterOrDigit() && c < 128 || c.toChar() in "-._~") append(c.toChar()) else append("%%%02X".format(c))
    }
  }

  private fun percentDecode(text: String): String? {
    val out = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
      val c = text[i]
      if (c == '%') {
        if (i + 2 >= text.length) return null
        val byte = text.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
        out.write(byte)
        i += 3
      } else {
        if (c.code > 127) return null
        out.write(c.code)
        i++
      }
    }
    return try {
      Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString()
    } catch (_: CharacterCodingException) {
      null
    }
  }
}

/**
 * The typed pairing code, for phones without Google's code scanner (decision 1 in docs/sync-design.md): 10 random
 * bytes as 16 Crockford base32 characters, shown as four groups of four. Reading it ignores case, spaces and hyphens,
 * and takes O as 0 and I or L as 1.
 */
object TypedCode {
  private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
  const val BYTES = 10

  fun format(code: ByteArray): String {
    require(code.size == BYTES)
    val out = StringBuilder()
    // 80 bits: two halves of 40 bits, 8 characters each.
    for (half in 0 until 2) {
      var bits = 0L
      for (i in 0 until 5) bits = (bits shl 8) or (code[half * 5 + i].toLong() and 0xff)
      for (i in 7 downTo 0) {
        out.append(ALPHABET[((bits shr (i * 5)) and 31).toInt()])
      }
    }
    return out.chunked(4).joinToString("-")
  }

  /** The 10 bytes, or null for anything that isn't a code. */
  fun parse(text: String): ByteArray? {
    val chars = text.filterNot { it == '-' || it.isWhitespace() }.uppercase().map {
      when (it) {
        'O' -> '0'
        'I', 'L' -> '1'
        else -> it
      }
    }
    if (chars.size != 16) return null
    val values = chars.map { ALPHABET.indexOf(it).takeIf { v -> v >= 0 } ?: return null }
    val out = ByteArray(BYTES)
    for (half in 0 until 2) {
      var bits = 0L
      for (i in 0 until 8) bits = (bits shl 5) or values[half * 8 + i].toLong()
      for (i in 0 until 5) out[half * 5 + i] = (bits shr ((4 - i) * 8)).toByte()
    }
    return out
  }
}
