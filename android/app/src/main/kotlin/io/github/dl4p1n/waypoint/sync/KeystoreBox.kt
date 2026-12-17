package io.github.dl4p1n.waypoint.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import io.github.dl4p1n.waypoint.sync.engine.KeyBox
import io.github.dl4p1n.waypoint.sync.engine.KeyUnavailable
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the device key with AES-256-GCM under a key made inside the Android Keystore (docs/design/sync-design.md 1.5). The
 * Keystore key can't be exported, isn't in any backup, and is lost with the app's data, so the sealed key only opens
 * on this phone, in this install. Android's [KeyBox] for the shared sync engine; the alias never changes, so a phone
 * paired before keeps opening its key.
 *
 * Only a key that's gone, or sealed bytes it can't open (damaged, or sealed under another key), read as "can't be
 * opened here", which asks to pair again. Any other Keystore failure is "not now" ([KeyUnavailable]): the phone stays
 * paired and the sync waits for the next try. Nothing here is ever logged.
 */
class KeystoreBox internal constructor(private val keys: Keys) : KeyBox {
  constructor(alias: String = ALIAS) : this(AndroidKeys(alias))

  /** Where the AES key lives: the Android Keystore, or a stand-in in tests. */
  internal interface Keys {
    /** The key, or null when there is none. Throws when the store can't be read. */
    fun find(): SecretKey?

    fun make(): SecretKey

    fun delete()
  }

  private class AndroidKeys(private val alias: String) : Keys {
    private val keyStore: KeyStore get() = KeyStore.getInstance(STORE).apply { load(null) }

    override fun find(): SecretKey? {
      val store = keyStore
      if (!store.containsAlias(alias)) return null
      // There, but not a key this can use or read right now: not the same as gone.
      return store.getKey(alias, null) as? SecretKey ?: throw KeyUnavailable("The Keystore key can't be read right now")
    }

    override fun make(): SecretKey {
      val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
      generator.init(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          .build()
      )
      return generator.generateKey()
    }

    override fun delete() {
      keyStore.deleteEntry(alias)
    }
  }

  /** The 12-byte nonce, then the ciphertext with its tag. A Keystore that can't be read now makes no new key. */
  override fun seal(plain: ByteArray): ByteArray {
    val key = readNow { keys.find() } ?: keys.make()
    val cipher = Cipher.getInstance(TRANSFORM)
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val sealed = cipher.doFinal(plain)
    return ByteBuffer.allocate(cipher.iv.size + sealed.size).put(cipher.iv).put(sealed).array()
  }

  override fun open(sealed: ByteArray): ByteArray? {
    if (sealed.size <= NONCE) return null
    val key = readNow { keys.find() } ?: return null
    return readNow {
      try {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, NONCE))
        cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
      } catch (_: AEADBadTagException) {
        // Damaged, or sealed under another key: this key will never open it.
        null
      } catch (_: KeyPermanentlyInvalidatedException) {
        null
      }
    }
  }

  override fun forget() {
    runCatching { keys.delete() }
  }

  /** Runs [block], turning any failure other than [KeyUnavailable] itself into one. */
  private inline fun <T> readNow(block: () -> T): T =
    try {
      block()
    } catch (e: KeyUnavailable) {
      throw e
    } catch (e: Exception) {
      // Only the kind is kept, never a message that might carry key material.
      throw KeyUnavailable("The Keystore can't be read right now (${e.javaClass.simpleName})")
    }

  companion object {
    const val ALIAS = "waypoint-sync-device-key"
    private const val STORE = "AndroidKeyStore"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val NONCE = 12
  }
}
