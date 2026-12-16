package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Addresses
import io.github.dl4p1n.waypoint.sync.Endpoint
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.Network.NW_PARAMETERS_DEFAULT_CONFIGURATION
import platform.Network.NW_PARAMETERS_DISABLE_PROTOCOL
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_set_state_changed_handler
import platform.Network.nw_browser_start
import platform.Network.nw_browser_state_cancelled
import platform.Network.nw_browser_state_failed
import platform.Network.nw_browser_state_ready
import platform.Network.nw_browser_state_waiting
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_create
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_endpoint_copy_address_string
import platform.Network.nw_endpoint_get_port
import platform.Network.nw_endpoint_get_type
import platform.Network.nw_endpoint_type_address
import platform.Network.nw_ip_options_set_version
import platform.Network.nw_ip_version_4
import platform.Network.nw_ip_version_6
import platform.Network.nw_ip_version_t
import platform.Network.nw_parameters_create
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_protocol_stack_copy_internet_protocol
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.Network.nw_txt_record_access_key
import platform.darwin.NSObject
import platform.darwin.dispatch_queue_create
import platform.posix.free

/**
 * The iPhone's [Finder]: Network framework's Bonjour browser for _waypoint-sync._tcp in local., keeping only services
 * whose TXT [key] is the value asked for, as Android's NsdFinder does. Each one is resolved to the IP address and port
 * it answers on by a plain TCP connection that is closed once it's up (the phone only ever pins and logs in on an IP,
 * never a name). The resolving connection is held to IPv4, since left to itself it often picks the PC's link-local
 * IPv6 address, which the phone can't keep; only when IPv4 doesn't answer is a routable IPv6 address taken.
 *
 * Needs NSLocalNetworkUsageDescription, and NSBonjourServices listing _waypoint-sync._tcp, in the app's Info.plist:
 * without them iOS refuses the browse and nothing is found. When the person has turned Local Network off for Waypoint,
 * the browse only waits (PolicyDenied), and [find] throws [LocalNetworkDenied] so the phone can say how to fix it.
 * Only runs while the phone is paired or pairing, or for a moment when Pair with your PC opens ([askForLocalNetwork]).
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class BonjourFinder(private val resolveMs: Long = 1_500) : Finder {
  override suspend fun find(key: String, value: String, timeoutMs: Long): List<Endpoint> {
    val queue = dispatch_queue_create("io.github.dl4p1n.waypoint.sync.browse", null)
    val services = Channel<NSObject>(Channel.UNLIMITED)
    val descriptor = nw_browse_descriptor_create_bonjour_service(Finder.SERVICE_TYPE, "local.")
    nw_browse_descriptor_set_include_txt_record(descriptor, true)
    val browser = nw_browser_create(descriptor, nw_parameters_create()) ?: return emptyList()
    nw_browser_set_queue(browser, queue)
    // Local Network not allowed (or its question still up): the browse waits, or fails, with PolicyDenied.
    val denied = AtomicBoolean(false)
    nw_browser_set_state_changed_handler(browser) { state, error ->
      when (state) {
        nw_browser_state_ready -> denied.store(false)
        nw_browser_state_waiting -> if (waitWhy(error) == WaitWhy.LOCAL_NETWORK) denied.store(true)
        nw_browser_state_failed, nw_browser_state_cancelled -> {
          if (waitWhy(error) == WaitWhy.LOCAL_NETWORK) denied.store(true)
          services.close()
        }
        else -> Unit
      }
    }
    nw_browser_set_browse_results_changed_handler(browser) { _, result, _ ->
      if (result != null && txtValue(result, key) == value) nw_browse_result_copy_endpoint(result)?.let { services.trySend(it) }
    }
    val found = ArrayList<Endpoint>()
    try {
      nw_browser_start(browser)
      withTimeoutOrNull(timeoutMs.milliseconds) {
        for (service in services) {
          found += withTimeoutOrNull(resolveMs.milliseconds) { resolve(service, nw_ip_version_4) }.orEmpty()
          // No IPv4 answer: a routable IPv6 address will do (link-local ones are still left out).
          if (found.isEmpty()) found += withTimeoutOrNull(resolveMs.milliseconds) { resolve(service, nw_ip_version_6) }.orEmpty()
          if (found.isNotEmpty()) break
        }
      }
    } finally {
      nw_browser_cancel(browser)
      services.close()
    }
    if (found.isEmpty() && denied.load()) throw LocalNetworkDenied()
    return found.sortedBy { if (':' in it.address) 1 else 0 }.distinct()
  }

  /**
   * A short browse that finds nothing on purpose, so iOS asks about Local Network when Pair with your PC opens, before
   * the person scans: a connection made while that question is up only waits for the answer.
   */
  suspend fun askForLocalNetwork(ms: Long = 1_500) {
    try {
      find("g", "", ms)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // Only the question mattered.
    }
  }

  /** The TXT record's value for [key], as text, or null when the service has none. */
  private fun txtValue(result: NSObject, key: String): String? {
    val txt = nw_browse_result_copy_txt_record_object(result) ?: return null
    var value: String? = null
    nw_txt_record_access_key(txt, key) { _, _, bytes, length ->
      if (bytes != null) value = bytes.reinterpret<ByteVar>().readBytes(length.toInt()).decodeToString()
      true
    }
    return value
  }

  /**
   * Where a Bonjour service answers over IP [version]: a plain TCP connection to it held to that version, the address
   * it reached, then closed.
   */
  private suspend fun resolve(service: NSObject, version: nw_ip_version_t): List<Endpoint> {
    val queue = dispatch_queue_create("io.github.dl4p1n.waypoint.sync.resolve", null)
    val parameters = nw_parameters_create_secure_tcp(NW_PARAMETERS_DISABLE_PROTOCOL, NW_PARAMETERS_DEFAULT_CONFIGURATION)
    val ip = nw_parameters_copy_default_protocol_stack(parameters)?.let(::nw_protocol_stack_copy_internet_protocol)
    if (ip != null) nw_ip_options_set_version(ip, version)
    val connection = nw_connection_create(service, parameters) ?: return emptyList()
    nw_connection_set_queue(connection, queue)
    try {
      val up =
        suspendCancellableCoroutine<Boolean> { ready ->
          nw_connection_set_state_changed_handler(connection) { state, _ ->
            if (!ready.isActive) return@nw_connection_set_state_changed_handler
            when (state) {
              nw_connection_state_ready -> ready.resume(true)
              nw_connection_state_failed, nw_connection_state_waiting, nw_connection_state_cancelled -> ready.resume(false)
              else -> Unit
            }
          }
          ready.invokeOnCancellation { nw_connection_cancel(connection) }
          nw_connection_start(connection)
        }
      if (!up) return emptyList()
      val remote = nw_path_copy_effective_remote_endpoint(nw_connection_copy_current_path(connection)) ?: return emptyList()
      if (nw_endpoint_get_type(remote) != nw_endpoint_type_address) return emptyList()
      val text = nw_endpoint_copy_address_string(remote)?.let { pointer -> pointer.toKString().also { free(pointer) } } ?: return emptyList()
      val address = text.substringBefore('%')
      if (address.lowercase().startsWith("fe80:")) return emptyList()
      val port = nw_endpoint_get_port(remote).toInt()
      return if (Addresses.isLiteral(address) && port in 1..65535) listOf(Endpoint(address, port)) else emptyList()
    } finally {
      nw_connection_cancel(connection)
    }
  }
}
