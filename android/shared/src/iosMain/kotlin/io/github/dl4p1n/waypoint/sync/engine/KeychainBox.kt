package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.PairCrypto
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.dataWithBytes
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * The iPhone's [KeyBox]: the device key waits in the Keychain as a generic password, readable after the first unlock
 * and only on this device (kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly), so it is never in an iCloud Keychain, a
 * backup that moves to another phone, or the identity file. What the identity file keeps as "sealed" is only a random
 * handle that names the Keychain item, so a copy of the file anywhere else opens nothing. The Keychain outlives the
 * app, so sealing a new key and [forget] take away every key this app left before. Nothing here is ever logged.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class KeychainBox(private val service: String = SERVICE) : KeyBox {
  override fun seal(plain: ByteArray): ByteArray {
    forget()
    val handle = PairCrypto.random(HANDLE)
    val added = withQuery(base(account(handle)) + mapOf(kSecValueData to plain.toNSData(), kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)) { SecItemAdd(it, null) }
    if (added != errSecSuccess) throw IllegalStateException("The Keychain didn't take the device key ($added)")
    return MARK + handle
  }

  override fun open(sealed: ByteArray): ByteArray? {
    if (sealed.size != MARK.size + HANDLE || !sealed.copyOfRange(0, MARK.size).contentEquals(MARK)) return null
    val handle = sealed.copyOfRange(MARK.size, sealed.size)
    return memScoped {
      val result = alloc<CFTypeRefVar>()
      val status = withQuery(base(account(handle)) + mapOf(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne)) { SecItemCopyMatching(it, result.ptr) }
      // Only a missing item means the key is gone. Anything else (errSecInteractionNotAllowed before the first unlock,
      // a busy Keychain) is "not now", so sync tries later instead of asking to pair again.
      if (status == errSecItemNotFound) return@memScoped null
      if (status != errSecSuccess) throw KeyUnavailable("The Keychain can't be read right now ($status)")
      (CFBridgingRelease(result.value) as? NSData)?.toByteArray()
    }
  }

  override fun forget() {
    withQuery(base(null)) { SecItemDelete(it) }
  }

  /** The service, and the account when one item is meant. Each value an Objective-C object, retained until the query is done. */
  private fun base(account: String?): Map<CFStringRef?, Any?> =
    mapOf(kSecClass to kSecClassGenericPassword, kSecAttrService to NSString.create(string = service)) + (account?.let { mapOf(kSecAttrAccount to NSString.create(string = it)) } ?: emptyMap())

  private fun account(handle: ByteArray) = PairCrypto.hex(handle)

  /**
   * Runs [block] with a CFDictionary of [query]. Values that are Core Foundation constants go in as they are, and
   * Objective-C objects through CFBridgingRetain, released once the dictionary (which retains its own) is made.
   */
  private fun <T> withQuery(query: Map<CFStringRef?, Any?>, block: (CFDictionaryRef?) -> T): T = memScoped {
    val retained = ArrayList<CFTypeRef?>()
    val values: List<CFTypeRef?> =
      query.values.map { v ->
        when (v) {
          is CPointer<*> -> v
          null -> null
          else -> CFBridgingRetain(v).also { retained += it }
        }
      }
    val dictionary = cfDictionary(query.keys.toList(), values)
    retained.forEach { CFRelease(it) }
    try {
      block(dictionary)
    } finally {
      CFRelease(dictionary)
    }
  }

  private fun MemScope.cfDictionary(keys: List<CFStringRef?>, values: List<CFTypeRef?>): CFDictionaryRef? =
    CFDictionaryCreate(
      null,
      allocArrayOf(*keys.toTypedArray()).reinterpret(),
      allocArrayOf(*values.toTypedArray()).reinterpret(),
      keys.size.convert(),
      kCFTypeDictionaryKeyCallBacks.ptr,
      kCFTypeDictionaryValueCallBacks.ptr,
    )

  private fun ByteArray.toNSData(): NSData = usePinned { NSData.dataWithBytes(it.addressOf(0), size.convert()) }

  private fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
  }

  companion object {
    const val SERVICE = "io.github.dl4p1n.waypoint.sync.device-key"
    private val MARK = "kc1".encodeToByteArray()
    private const val HANDLE = 16
  }
}
