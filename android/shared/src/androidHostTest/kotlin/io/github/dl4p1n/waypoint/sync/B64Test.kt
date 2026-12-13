package io.github.dl4p1n.waypoint.sync

import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** B64 reads and writes base64url exactly as java.util.Base64 did before pairing moved to shared code. */
class B64Test {
  private val random = Random(20261213)

  private fun java(text: String): ByteArray? {
    if (!Regex("^[A-Za-z0-9_-]*$").matches(text) || text.length % 4 == 1) return null
    val bytes = runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull() ?: return null
    return bytes.takeIf { Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text }
  }

  @Test
  fun writesAsJavaDid() {
    repeat(2000) {
      val bytes = random.nextBytes(random.nextInt(0, 70))
      assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), B64.encode(bytes))
    }
  }

  @Test
  fun readsAsJavaDid() {
    val alphabet = "AQgw_-zZ09+/=. "
    val wrong =
      List(50_000) { String(CharArray(random.nextInt(0, 12)) { alphabet[random.nextInt(alphabet.length)] }) }
        .filter { java(it)?.toList() != B64.decode(it)?.toList() }
        .distinct()
    assertEquals(emptyList(), wrong.take(20))
  }

  @Test
  fun percentDecodingIsStrictUtf8AsJavaWas() {
    // Each byte sequence as %XX, read back only when it's well-formed UTF-8.
    val wrong = mutableListOf<String>()
    repeat(20_000) {
      val bytes = random.nextBytes(random.nextInt(1, 5))
      val javaText =
        runCatching {
            Charsets.UTF_8.newDecoder()
              .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
              .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
              .decode(java.nio.ByteBuffer.wrap(bytes))
              .toString()
          }
          .getOrNull()
      val ours = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
      if (javaText != ours) wrong += bytes.joinToString(" ") { (it.toInt() and 0xff).toString(16) }
    }
    assertEquals(emptyList(), wrong.take(20))
  }
}
