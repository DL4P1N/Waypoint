package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Addresses
import io.github.dl4p1n.waypoint.sync.NetworkReach
import kotlin.concurrent.AtomicReference
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_interface_type_wired
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.darwin.NSObject
import platform.darwin.dispatch_queue_create
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.darwin.inet_ntop
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.INET6_ADDRSTRLEN
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6

/**
 * What the iPhone's network can reach right now, as Android's NsdFinder.reach says it: the home network while the
 * current path runs over Wi-Fi or Ethernet, and a VPN such as Tailscale while an interface holds an address in its
 * range (a Tailscale tunnel that only carries its own addresses never becomes the default path). Watches the path
 * with nw_path_monitor from the first [current] until [stop]. Call [current] off the main thread: it lists the
 * interfaces each time.
 */
@OptIn(ExperimentalForeignApi::class)
class IosNetworkReach {
  @Volatile private var lan = false
  /** The running monitor. Swapped in with compareAndSet, so two first calls at once start only one. */
  private val monitor = AtomicReference<NSObject?>(null)

  /** The reach now. The first call starts watching; until the first path comes in, home addresses count as reachable. */
  fun current(): NetworkReach {
    if (monitor.value == null) start()
    return NetworkReach(lan = lan, vpn = tailscaleUp())
  }

  private fun start() {
    val monitor = nw_path_monitor_create() ?: return
    // Another call got there first: this one was never started, so it's simply dropped.
    if (!this.monitor.compareAndSet(null, monitor)) return
    lan = true
    nw_path_monitor_set_update_handler(monitor) { path ->
      lan = nw_path_get_status(path) == nw_path_status_satisfied && (nw_path_uses_interface_type(path, nw_interface_type_wifi) || nw_path_uses_interface_type(path, nw_interface_type_wired))
    }
    nw_path_monitor_set_queue(monitor, dispatch_queue_create("io.github.dl4p1n.waypoint.sync.reach", null))
    nw_path_monitor_start(monitor)
  }

  /** Stops watching. A later [current] starts again with a new monitor, since a cancelled one can't be restarted. */
  fun stop() {
    monitor.getAndSet(null)?.let(::nw_path_monitor_cancel)
  }

  /** Whether any interface that's up has a Tailscale address (100.64.0.0/10 or fd7a:115c:a1e0::/48). */
  private fun tailscaleUp(): Boolean = memScoped {
    val list = alloc<CPointerVar<ifaddrs>>()
    if (getifaddrs(list.ptr) != 0) return@memScoped false
    try {
      val text = allocArray<ByteVar>(INET6_ADDRSTRLEN)
      var at = list.value
      while (at != null) {
        val entry = at.pointed
        val address = entry.ifa_addr
        val family = address?.pointed?.sa_family?.toInt()
        val shown =
          when (family) {
            AF_INET -> inet_ntop(AF_INET, address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr, text, INET6_ADDRSTRLEN.toUInt())?.toKString()
            AF_INET6 -> inet_ntop(AF_INET6, address.reinterpret<sockaddr_in6>().pointed.sin6_addr.ptr, text, INET6_ADDRSTRLEN.toUInt())?.toKString()
            else -> null
          }
        if (shown != null && Addresses.isTailscale(shown)) return@memScoped true
        at = entry.ifa_next
      }
      false
    } finally {
      freeifaddrs(list.value)
    }
  }
}
