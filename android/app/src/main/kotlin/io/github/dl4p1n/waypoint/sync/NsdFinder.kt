package io.github.dl4p1n.waypoint.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import io.github.dl4p1n.waypoint.sync.engine.Finder
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's [Finder] for the shared sync engine: finds Waypoint listeners with the phone's own mDNS (docs/design/sync-design.md 2.2): discoverServices for
 * _waypoint-sync._tcp, each one resolved (registerServiceInfoCallback on API 34 and up, resolveService below) and
 * kept only when its TXT value matches. No permission or multicast lock is needed on API 26 to 36. The manager is only
 * asked for inside [find], which only runs while paired or pairing.
 */
class NsdFinder(private val context: Context) : Finder {
  override suspend fun find(key: String, value: String, timeoutMs: Long): List<Endpoint> {
    val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
    val services = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener =
      object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
          services.trySend(info)
        }

        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
          services.close()
        }

        override fun onDiscoveryStarted(serviceType: String?) = Unit

        override fun onDiscoveryStopped(serviceType: String?) = Unit

        override fun onServiceLost(info: NsdServiceInfo?) = Unit

        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
      }
    val found = ArrayList<Endpoint>()
    try {
      nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
      withTimeoutOrNull(timeoutMs) {
        for (info in services) {
          val resolved = withTimeoutOrNull(RESOLVE_MS) { resolve(nsd, info) } ?: continue
          val txt = resolved.attributes[key]?.toString(Charsets.UTF_8)
          if (txt != value) continue
          found += addresses(resolved).map { Endpoint(it.hostAddress!!.substringBefore('%'), resolved.port) }.filter { Addresses.isLiteral(it.address) }
          if (found.isNotEmpty()) break
        }
      }
    } finally {
      runCatching { nsd.stopServiceDiscovery(listener) }
    }
    // IPv4 first: a phone's IPv6 link-local routes are the least likely to work.
    return found.sortedBy { if (':' in it.address) 1 else 0 }.distinct()
  }

  private fun addresses(info: NsdServiceInfo): List<InetAddress> =
    if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
    else {
      @Suppress("DEPRECATION")
      listOfNotNull(info.host)
    }.filterNot { it is Inet6Address && it.isLinkLocalAddress }

  private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
    if (Build.VERSION.SDK_INT >= 34) {
      suspendCancellableCoroutine { done ->
        val executor = Executors.newSingleThreadExecutor()
        val callback =
          object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
              if (done.isActive) done.resume(null)
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
              if (updated.hostAddresses.isNotEmpty() && done.isActive) done.resume(updated)
            }

            override fun onServiceLost() = Unit

            override fun onServiceInfoCallbackUnregistered() = Unit
          }
        nsd.registerServiceInfoCallback(info, executor, callback)
        done.invokeOnCancellation { runCatching { nsd.unregisterServiceInfoCallback(callback) }; executor.shutdown() }
      }
    } else {
      suspendCancellableCoroutine { done ->
        @Suppress("DEPRECATION")
        nsd.resolveService(
          info,
          object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
              if (done.isActive) done.resume(null)
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
              if (done.isActive) done.resume(serviceInfo)
            }
          },
        )
      }
    }

  companion object {
    const val TYPE = Finder.SERVICE_TYPE
    private const val RESOLVE_MS = 1_500L

    /** Whether the phone is on Wi-Fi or Ethernet (home addresses), and whether a VPN such as Tailscale is up. */
    fun reach(context: Context): NetworkReach {
      val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkReach(lan = false, vpn = false)
      @Suppress("DEPRECATION") val all = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
      return NetworkReach(
        lan = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
        vpn = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
      )
    }
  }
}
