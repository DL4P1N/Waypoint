package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.sync.engine.KeyUnavailable
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * KeystoreBox's answers, with a stand-in for the Keystore: gone is "pair again", a failure now is "wait" (KeyUnavailable,
 * which the engine counts as still paired: SyncEngineTest).
 */
class KeystoreBoxTest {
  private class FakeKeys : KeystoreBox.Keys {
    var key: SecretKey? = null
    var failure: Exception? = null

    override fun find(): SecretKey? {
      failure?.let { throw it }
      return key
    }

    override fun make(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }

    override fun delete() {
      key = null
    }
  }

  private val keys = FakeKeys()
  private val box = KeystoreBox(keys)
  private val plain = ByteArray(32) { it.toByte() }

  @Test
  fun what_it_sealed_opens_again() {
    assertArrayEquals(plain, box.open(box.seal(plain)))
  }

  @Test
  fun a_key_thats_gone_or_another_key_opens_nothing() {
    val sealed = box.seal(plain)
    keys.make()
    assertNull("Sealed under another key", box.open(sealed))
    box.forget()
    assertNull("No key at all", box.open(sealed))
    assertNull("Damaged", box.open(ByteArray(5)))
  }

  @Test
  fun a_keystore_that_cant_be_read_now_is_not_a_missing_key() {
    val sealed = box.seal(plain)
    keys.failure = KeyStoreException("made up failure")
    assertThrows(KeyUnavailable::class.java) { box.open(sealed) }
    keys.failure = ProviderException("made up failure")
    assertThrows(KeyUnavailable::class.java) { box.open(sealed) }
    // Sealing doesn't make a new key over one it couldn't read.
    val before = keys.key
    assertThrows(KeyUnavailable::class.java) { box.seal(plain) }
    assertSame(before, keys.key)
    keys.failure = null
    assertArrayEquals(plain, box.open(sealed))
  }
}
