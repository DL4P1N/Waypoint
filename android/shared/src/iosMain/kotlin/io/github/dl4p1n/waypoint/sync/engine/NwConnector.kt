package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.PairCrypto
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Network.NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_tcp_options_set_connection_timeout
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.sec_protocol_options_set_min_tls_protocol_version
import platform.Security.sec_protocol_options_set_verify_block
import platform.Security.sec_trust_copy_ref
import platform.Security.tls_protocol_version_TLSv12
import platform.darwin.NSObject
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t

/**
 * The iPhone's [Connector]: TLS over TCP with Network framework's nw_connection (docs/design/sync-design.md 2.4), trusting a
 * listener only when the SHA-256 of its leaf certificate is one of the pins, exactly as Android's PinnedTls does. The
 * pin is the only trust, so dates and names aren't checked and a phone with a wrong clock still connects; there is no
 * way to accept a certificate that isn't pinned. No host name is checked because there is none: the address is an IP
 * and the pin decides. TLS 1.2 at least, 1.3 when the PC offers it.
 *
 * Needs NSLocalNetworkUsageDescription in the app's Info.plist (iOS asks the person before the first connection on the
 * home network). The device key only ever travels inside a connection this opened.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class NwConnector(private val connectMs: Long = 1_500, private val handshakeMs: Long = 10_000, private val readMs: Long = 30_000) : Connector {
  override suspend fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel {
    val queue = dispatch_queue_create("io.github.dl4p1n.waypoint.sync.connection", null)!!
    val pinRefused = AtomicBoolean(false)
    val parameters =
      nw_parameters_create_secure_tcp(
        { tls ->
          val security = nw_tls_copy_sec_protocol_options(tls)
          sec_protocol_options_set_min_tls_protocol_version(security, tls_protocol_version_TLSv12)
          sec_protocol_options_set_verify_block(
            security,
            { _, trust, complete ->
              // Nothing may escape into the C block: anything that goes wrong refuses the certificate.
              val pinned =
                try {
                  val fingerprint = leafFingerprint(trust)
                  val pinned = fingerprint != null && pins.any { PairCrypto.same(it, fingerprint) }
                  if (!pinned) pinRefused.store(true)
                  if (fingerprint != null) seen(fingerprint)
                  pinned
                } catch (_: Throwable) {
                  false
                }
              complete?.invoke(pinned)
            },
            queue,
          )
        },
        { tcp -> nw_tcp_options_set_connection_timeout(tcp, ((connectMs + 999) / 1000).toUInt()) },
      )
    // Why it last said it was waiting: Local Network, when it never came up, says how to fix it.
    val lastWait = AtomicReference<WaitWhy?>(null)
    val connection = nw_connection_create(nw_endpoint_create_host(endpoint.address, endpoint.port.toString()), parameters) ?: throw ConnectionError("No connection could be made")
    nw_connection_set_queue(connection, queue)
    try {
      withTimeout((connectMs + handshakeMs).milliseconds) {
        suspendCancellableCoroutine<Unit> { ready ->
          nw_connection_set_state_changed_handler(connection) { state, error ->
            if (!ready.isActive) return@nw_connection_set_state_changed_handler
            val why = waitWhy(error)
            if (state == nw_connection_state_waiting) lastWait.store(why)
            // Waiting is often iOS asking about Local Network: it carries on by itself once allowed, so keep waiting.
            when (ConnectWait.step(linkState(state), why, pinRefused.load())) {
              ConnectStep.READY -> ready.resume(Unit)
              ConnectStep.FAIL -> ready.resumeWithException(ConnectWait.failure(pinRefused.load(), lastWait.load(), "Couldn't connect"))
              ConnectStep.WAIT -> Unit
            }
          }
          ready.invokeOnCancellation { nw_connection_cancel(connection) }
          nw_connection_start(connection)
        }
      }
    } catch (e: TimeoutCancellationException) {
      nw_connection_cancel(connection)
      throw ConnectWait.failure(pinRefused.load(), lastWait.load(), "Timed out connecting")
    } catch (e: Throwable) {
      nw_connection_cancel(connection)
      throw e
    }
    return NwChannel(connection, queue, readMs)
  }

  /** The SHA-256 of the leaf certificate's DER bytes, or null when there isn't one. */
  private fun leafFingerprint(trust: NSObject?): ByteArray? {
    val ref = sec_trust_copy_ref(trust) ?: return null
    try {
      val chain = SecTrustCopyCertificateChain(ref) ?: return null
      try {
        if (CFArrayGetCount(chain) < 1) return null
        val leaf: SecCertificateRef = CFArrayGetValueAtIndex(chain, 0)?.reinterpret() ?: return null
        val der = SecCertificateCopyData(leaf) ?: return null
        try {
          val length = CFDataGetLength(der).toInt()
          val bytes = CFDataGetBytePtr(der)?.reinterpret<ByteVar>()?.readBytes(length) ?: return null
          return PairCrypto.fingerprint(bytes)
        } finally {
          CFRelease(der)
        }
      } finally {
        CFRelease(chain)
      }
    } finally {
      CFRelease(ref)
    }
  }
}

/** Framed messages over an nw_connection that is ready. Closing it cancels the connection at once. */
@OptIn(ExperimentalForeignApi::class)
private class NwChannel(private val connection: nw_connection_t, private val queue: dispatch_queue_t, private val readMs: Long) : MessageChannel {
  @Volatile private var ended = false
  private val reader = FrameReader(::read)

  override suspend fun send(message: JsonObject) {
    val bytes = Framing.encode(message)
    val data = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.convert(), queue, null) }
    withDeadline("Timed out sending") {
      suspendCancellableCoroutine<Unit> { sent ->
        nw_connection_send(connection, data, NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT, true) { error ->
          if (!sent.isActive) return@nw_connection_send
          if (error == null) sent.resume(Unit) else sent.resumeWithException(ConnectionError("The connection broke while sending"))
        }
      }
    }
  }

  override suspend fun receive(): JsonObject? = withDeadline("Timed out waiting for the listener") { reader.next() }

  /** Up to [max] bytes as they come, or null once the listener has finished sending. */
  private suspend fun read(max: Int): ByteArray? {
    if (ended) return null
    return suspendCancellableCoroutine { got ->
      nw_connection_receive(connection, 1u, max.toUInt()) { content, _, complete, error ->
        if (!got.isActive) return@nw_connection_receive
        val bytes = content?.let(::bytesOf)
        if (complete) ended = true
        when {
          bytes != null && bytes.isNotEmpty() -> got.resume(bytes)
          error != null -> got.resumeWithException(ConnectionError("The connection broke while reading"))
          else -> got.resume(null)
        }
      }
    }
  }

  private fun bytesOf(data: NSObject): ByteArray {
    val parts = ArrayList<ByteArray>()
    dispatch_data_apply(data) { _, _, buffer, size ->
      if (buffer != null && size > 0u) parts += buffer.reinterpret<ByteVar>().readBytes(size.toInt())
      true
    }
    return if (parts.size == 1) parts[0] else parts.fold(ByteArray(0)) { all, part -> all + part }
  }

  /** Gives up on a listener that says nothing for [readMs], and cancels the connection so nothing hangs on it. */
  private suspend fun <T> withDeadline(why: String, block: suspend () -> T): T =
    try {
      withTimeout(readMs.milliseconds) { block() }
    } catch (e: TimeoutCancellationException) {
      nw_connection_cancel(connection)
      throw ConnectionError(why, e)
    }

  override fun close() {
    ended = true
    nw_connection_cancel(connection)
  }
}
