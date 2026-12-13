package io.github.dl4p1n.waypoint.core.crypto

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The plain-Kotlin SHA-256 and HMAC give the JVM's own answers, for every length around the block edges and more. */
class Sha256Test {
  private val random = Random(20261213)

  @Test
  fun digestsMatchTheJvm() {
    for (length in (0..300) + listOf(1000, 4096, 65_537)) {
      val data = random.nextBytes(length)
      assertEquals(MessageDigest.getInstance("SHA-256").digest(data).toHex(), Sha256.digest(data).toHex(), "length $length")
    }
  }

  @Test
  fun hmacsMatchTheJvm() {
    for (keyLength in listOf(1, 16, 32, 63, 64, 65, 100, 200)) {
      for (length in listOf(0, 1, 55, 56, 64, 300)) {
        val key = random.nextBytes(keyLength)
        val data = random.nextBytes(length)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
        assertEquals(mac.toHex(), Sha256.hmac(key, data).toHex(), "key $keyLength, data $length")
      }
    }
  }

  @Test
  fun aKnownAnswer() {
    assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.digest("abc".encodeToByteArray()).toHex())
  }
}
