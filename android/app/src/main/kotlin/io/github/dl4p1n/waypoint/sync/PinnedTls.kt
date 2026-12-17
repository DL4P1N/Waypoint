package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.sync.engine.ConnectionError
import io.github.dl4p1n.waypoint.sync.engine.Connector
import io.github.dl4p1n.waypoint.sync.engine.FrameReader
import io.github.dl4p1n.waypoint.sync.engine.Framing
import io.github.dl4p1n.waypoint.sync.engine.MessageChannel
import io.github.dl4p1n.waypoint.sync.engine.PinMismatch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * Trusts a listener only when the SHA-256 of its leaf certificate is one of [pins] (docs/design/sync-design.md 2.4). The pin
 * is the only trust, so dates and names aren't checked, and a phone with a wrong clock still connects. There is no
 * way to accept a certificate that isn't pinned. [seen] hears every leaf fingerprint, pinned or not, so a typed code
 * can learn the certificate on a first connection that fails, then pin it on the next.
 */
class PinnedTrustManager(private val pins: List<ByteArray>, private val seen: (ByteArray) -> Unit = {}) : X509TrustManager {
  /** Whether this refused the listener's certificate, so the connector can say [PinMismatch]. */
  @Volatile var refused = false
    private set

  override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
    val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate").also { refused = true }
    val fingerprint = PairCrypto.fingerprint(leaf.encoded)
    seen(fingerprint)
    if (pins.none { PairCrypto.same(it, fingerprint) }) {
      refused = true
      throw CertificateException("This isn't the pinned certificate")
    }
  }

  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = throw CertificateException("The phone never takes connections")

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * Android's [Connector] for the shared sync engine: TLS over a raw socket with a pinning trust manager
 * (docs/design/sync-design.md 2.4). API 26 to 28 get TLS 1.2, 29 and up TLS 1.3. No host name is checked because there is
 * none: the address is an IP and the pin decides. A certificate that isn't pinned ends the handshake with
 * [PinMismatch], before anything is sent.
 */
class TlsConnector(private val connectMs: Int = 1500, private val readMs: Int = 30_000) : Connector {
  override suspend fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel =
    withContext(Dispatchers.IO) {
      val trust = PinnedTrustManager(pins, seen)
      val context = SSLContext.getInstance("TLS")
      context.init(null, arrayOf(trust), SecureRandom())
      val socket = context.socketFactory.createSocket() as SSLSocket
      try {
        socket.connect(InetSocketAddress(endpoint.address, endpoint.port), connectMs)
        socket.soTimeout = maxOf(connectMs, 10_000)
        val wanted = listOf("TLSv1.3", "TLSv1.2")
        socket.enabledProtocols = wanted.filter { it in socket.supportedProtocols }.toTypedArray()
        socket.startHandshake()
        socket.soTimeout = readMs
        SocketChannel(socket)
      } catch (e: Exception) {
        runCatching { socket.close() }
        if (trust.refused) throw PinMismatch()
        throw e
      }
    }
}

/**
 * Framed messages over a connected socket. A broken or timed-out socket is a [ConnectionError], as the shared
 * session code expects. Reads and writes block the thread they run on; an ask that runs out of time closes the
 * channel, which ends them.
 */
class SocketChannel(private val socket: Socket) : MessageChannel {
  private val reader = streamFrames(BufferedInputStream(socket.getInputStream()))
  private val output = BufferedOutputStream(socket.getOutputStream())

  override suspend fun send(message: JsonObject) =
    try {
      output.write(Framing.encode(message))
      output.flush()
    } catch (e: IOException) {
      throw ConnectionError("The connection broke while sending", e)
    }

  override suspend fun receive(): JsonObject? =
    try {
      reader.next()
    } catch (e: IOException) {
      throw ConnectionError("The connection broke while reading", e)
    }

  override fun close() = runCatching { socket.close() }.let {}
}

/** The shared [FrameReader] over a blocking stream: one read at a time, null once the stream has ended. */
fun streamFrames(input: InputStream): FrameReader =
  FrameReader { max ->
    val buffer = ByteArray(minOf(max, 64 * 1024))
    val n =
      try {
        input.read(buffer)
      } catch (_: EOFException) {
        -1
      }
    if (n < 0) null else buffer.copyOf(n)
  }
