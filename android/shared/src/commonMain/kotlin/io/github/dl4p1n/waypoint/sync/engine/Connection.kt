package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Endpoint
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonObject

/** One connection to a listener, carrying framed messages in turn. */
interface MessageChannel : AutoCloseable {
  /** Sends one message, or throws a [ConnectionError]. */
  suspend fun send(message: JsonObject)

  /** The next message, or null once the listener has closed the connection. Throws a [ConnectionError] when it breaks. */
  suspend fun receive(): JsonObject?
}

/**
 * Opens connections to listeners: the only place the phone makes a socket (TlsConnector on Android, NwConnector on the
 * iPhone). Tests count what it's asked for.
 */
fun interface Connector {
  /**
   * A handshaken connection whose leaf certificate's SHA-256 is one of [pins], or an exception: [PinMismatch] when the
   * listener answered with a certificate that isn't pinned, anything else when it couldn't be reached. [seen] hears
   * every leaf fingerprint, pinned or not, so a typed code can learn the certificate on a first connection that fails
   * and pin it on the next.
   */
  suspend fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel
}

/** Finds listeners on the home network by mDNS (docs/design/sync-design.md 2.2): NsdFinder on Android, BonjourFinder on the iPhone. */
fun interface Finder {
  /** Listeners of _waypoint-sync._tcp whose TXT [key] is [value]: g= for a group's PCs, t= for a typed code. */
  suspend fun find(key: String, value: String, timeoutMs: Long): List<Endpoint>

  companion object {
    /** The Bonjour service type every Waypoint listener announces. */
    const val SERVICE_TYPE = "_waypoint-sync._tcp"
  }
}

/** A connection that broke, timed out or couldn't be made. Nothing about the person's data is in the message. */
open class ConnectionError(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The listener's leaf certificate isn't one of the pins: it isn't the PC the phone means to talk to. */
class PinMismatch : ConnectionError("This isn't the pinned certificate")

/**
 * The phone isn't allowed on the local network: on the iPhone, Local Network is off for Waypoint (or its question is
 * still up). Every address on the home network would fail the same way, so the phone stops trying and says how to fix it.
 */
class LocalNetworkDenied : ConnectionError("Local network access is off")

/** What the phone proves itself with: its device id and its device key, which only ever travels inside pinned TLS. */
class Credentials(val device: String, val key: ByteArray) {
  override fun toString() = "Credentials($device)"
}

/** Runs [block], giving null for any failure but cancellation, which goes on up so a cut-off ask stops at once. */
internal inline fun <T> attempt(block: () -> T): T? =
  try {
    block()
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    null
  }

/** Whether [e], or anything that caused it, is a [LocalNetworkDenied]. */
internal fun isLocalNetworkDenied(e: Throwable): Boolean {
  var cause: Throwable? = e
  while (cause != null) {
    if (cause is LocalNetworkDenied) return true
    cause = cause.cause
  }
  return false
}

/** Whether [e], or anything that caused it, is a [PinMismatch]. */
internal fun isPinFailure(e: Throwable): Boolean {
  var cause: Throwable? = e
  while (cause != null) {
    if (cause is PinMismatch) return true
    cause = cause.cause
  }
  return false
}
