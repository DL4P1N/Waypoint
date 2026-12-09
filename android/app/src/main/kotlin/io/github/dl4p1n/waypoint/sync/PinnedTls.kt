package io.github.dl4p1n.waypoint.sync

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.serialization.json.JsonObject

/**
 * Trusts a listener only when the SHA-256 of its leaf certificate is one of [pins] (docs/sync-design.md 2.4). The pin
 * is the only trust, so dates and names aren't checked, and a phone with a wrong clock still connects. There is no
 * way to accept a certificate that isn't pinned. [seen] hears every leaf fingerprint, pinned or not, so a typed code
 * can learn the certificate on a first connection that fails, then pin it on the next.
 */
class PinnedTrustManager(private val pins: List<ByteArray>, private val seen: (ByteArray) -> Unit = {}) : X509TrustManager {
  override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
    val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
    val fingerprint = PairCrypto.fingerprint(leaf.encoded)
    seen(fingerprint)
    if (pins.none { PairCrypto.same(it, fingerprint) }) throw CertificateException("This isn't the pinned certificate")
  }

  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = throw CertificateException("The phone never takes connections")

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Opens connections to listeners. The only place the phone makes a socket. Tests count what it's asked for. */
fun interface Connector {
  /** A pinned, handshaken connection, or an exception. [seen] hears the certificate's fingerprint. */
  fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel
}

/**
 * TLS over a raw socket with a pinning trust manager (docs/sync-design.md 2.4). API 26 to 28 get TLS 1.2, 29 and up
 * TLS 1.3. No host name is checked because there is none: the address is an IP and the pin decides.
 */
class TlsConnector(private val connectMs: Int = 1500, private val readMs: Int = 30_000) : Connector {
  override fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel {
    val context = SSLContext.getInstance("TLS")
    context.init(null, arrayOf(PinnedTrustManager(pins, seen)), SecureRandom())
    val socket = context.socketFactory.createSocket() as SSLSocket
    try {
      socket.connect(InetSocketAddress(endpoint.address, endpoint.port), connectMs)
      socket.soTimeout = maxOf(connectMs, 10_000)
      val wanted = listOf("TLSv1.3", "TLSv1.2")
      socket.enabledProtocols = wanted.filter { it in socket.supportedProtocols }.toTypedArray()
      socket.startHandshake()
      socket.soTimeout = readMs
      return SocketChannel(socket)
    } catch (e: Exception) {
      runCatching { socket.close() }
      throw e
    }
  }
}

/** Framed messages over a connected socket. */
class SocketChannel(private val socket: java.net.Socket) : MessageChannel {
  private val reader = FrameReader(BufferedInputStream(socket.getInputStream()))
  private val writer = FrameWriter(BufferedOutputStream(socket.getOutputStream()))

  override fun send(message: JsonObject) = writer.send(message)

  override fun receive(): JsonObject? = reader.next()

  override fun close() = runCatching { socket.close() }.let {}
}
