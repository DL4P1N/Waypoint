package io.github.dl4p1n.waypoint.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.dl4p1n.waypoint.sync.engine.KeyBox
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the device key with AES-256-GCM under a key made inside the Android Keystore (docs/sync-design.md 1.5). The
 * Keystore key can't be exported, isn't in any backup, and is lost with the app's data, so the sealed key only opens
 * on this phone, in this install. Android's [KeyBox] for the shared sync engine; the alias never changes, so a phone
 * paired before keeps opening its key.
 */
class KeystoreBox(private val alias: String = ALIAS) : KeyBox {
  private val keyStore: KeyStore get() = KeyStore.getInstance(STORE).apply { load(null) }

  private fun key(create: Boolean): SecretKey? {
    (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
    if (!create) return null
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

  /** The 12-byte nonce, then the ciphertext with its tag. */
  override fun seal(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORM)
    cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
    val sealed = cipher.doFinal(plain)
    return ByteBuffer.allocate(cipher.iv.size + sealed.size).put(cipher.iv).put(sealed).array()
  }

  override fun open(sealed: ByteArray): ByteArray? =
    runCatching {
        if (sealed.size <= NONCE) return null
        val key = key(create = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, NONCE))
        cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
      }
      .getOrNull()

  override fun forget() {
    runCatching { keyStore.deleteEntry(alias) }
  }

  companion object {
    const val ALIAS = "waypoint-sync-device-key"
    private const val STORE = "AndroidKeyStore"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val NONCE = 12
  }
}
