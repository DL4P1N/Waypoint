package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.core.crypto.Sha256
import io.github.dl4p1n.waypoint.core.crypto.secureRandomBytes
import io.github.dl4p1n.waypoint.core.crypto.toHex
import kotlin.io.encoding.Base64

/**
 * The byte layouts of pairing and login (docs/design/sync-design.md 2.2 to 2.4), as sync/vectors/crypto.json fixes them.
 * Only SHA-256 and HMAC-SHA256 (core/crypto/Sha256.kt), and the platform's secure random bytes.
 */
object PairCrypto {
  private const val DEVICE = "waypoint device v1"
  private const val GROUP = "waypoint group v1"

  fun sha256(vararg parts: ByteArray): ByteArray = Sha256.digest(parts.fold(ByteArray(0)) { all, part -> all + part })

  fun hmac(key: ByteArray, message: ByteArray): ByteArray = Sha256.hmac(key, message)

  /** Each part as a 4-byte big-endian length, then its bytes. */
  fun fields(vararg parts: ByteArray): ByteArray {
    val out = ByteArray(parts.sumOf { it.size + 4 })
    var at = 0
    for (part in parts) {
      for (shift in intArrayOf(24, 16, 8, 0)) out[at++] = (part.size ushr shift).toByte()
      part.copyInto(out, at)
      at += part.size
    }
    return out
  }

  /** What the PC keeps instead of the device key: SHA-256("waypoint device v1" then the key). */
  fun verifier(deviceKey: ByteArray): ByteArray = sha256(DEVICE.encodeToByteArray(), deviceKey)

  /** The SHA-256 of a certificate's DER bytes, the pin. */
  fun fingerprint(certificateDer: ByteArray): ByteArray = sha256(certificateDer)

  /** The mDNS TXT g=: the first 8 hex characters of SHA-256("waypoint group v1" then the group id). */
  fun groupHash(groupId: ByteArray): String = hex(sha256(GROUP.encodeToByteArray(), groupId)).take(8)

  /**
   * The message both pairing proofs sign: fields("waypoint pair v1 phone" or "... pc", pairing id, group id,
   * fingerprint, device id as its 16 bytes, verifier).
   */
  fun pairMessage(side: String, pairingId: ByteArray, groupId: ByteArray, fingerprint: ByteArray, deviceId: String, verifier: ByteArray): ByteArray =
    fields("waypoint pair v1 $side".encodeToByteArray(), pairingId, groupId, fingerprint, unhex(deviceId), verifier)

  /** The phone's proof that it read this code in time. */
  fun phoneProof(pairingKey: ByteArray, pairingId: ByteArray, groupId: ByteArray, fingerprint: ByteArray, deviceId: String, verifier: ByteArray): ByteArray =
    hmac(pairingKey, pairMessage("phone", pairingId, groupId, fingerprint, deviceId, verifier))

  /** The PC's answer, which shows it saw the same code. */
  fun pcAnswer(pairingKey: ByteArray, pairingId: ByteArray, groupId: ByteArray, fingerprint: ByteArray, deviceId: String, verifier: ByteArray): ByteArray =
    hmac(pairingKey, pairMessage("pc", pairingId, groupId, fingerprint, deviceId, verifier))

  /** What a typed code stands for: the pairing key, the pairing id and the mDNS TXT t= while it's live. */
  data class Typed(val key: ByteArray, val id: ByteArray, val find: String)

  fun typed(code: ByteArray): Typed =
    Typed(
      key = sha256(fields("waypoint typed code v1 key".encodeToByteArray(), code)),
      id = sha256(fields("waypoint typed code v1 id".encodeToByteArray(), code)).copyOf(8),
      find = hex(sha256(fields("waypoint typed code v1 find".encodeToByteArray(), code))).take(8),
    )

  /** Compares two secrets in time that doesn't depend on where they differ. */
  fun same(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var difference = 0
    for (i in a.indices) difference = difference or (a[i].toInt() xor b[i].toInt())
    return difference == 0
  }

  fun random(size: Int): ByteArray = secureRandomBytes(size)

  /** A new device id: 16 random bytes as 32 lowercase hex characters. */
  fun newDeviceId(): String = hex(random(16))

  fun hex(bytes: ByteArray): String = bytes.toHex()

  fun unhex(text: String): ByteArray {
    require(text.length % 2 == 0) { "Hex needs an even length" }
    return ByteArray(text.length / 2) { i -> text.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
  }
}

/** Base64url without padding, as every binary value in the QR and in messages is written. */
object B64 {
  private val ALPHABET = Regex("^[A-Za-z0-9_-]*$")

  private val urlSafe = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

  fun encode(bytes: ByteArray): String = urlSafe.encode(bytes)

  /** The bytes, or null for anything that isn't base64url without padding (padding, + or /, a bad length). */
  fun decode(text: String): ByteArray? {
    if (!ALPHABET.matches(text) || text.length % 4 == 1) return null
    return runCatching { urlSafe.decode(text) }.getOrNull()?.takeIf { encode(it) == text }
  }

  /** The bytes when there are exactly [size] of them. */
  fun decode(text: String, size: Int): ByteArray? = decode(text)?.takeIf { it.size == size }
}
