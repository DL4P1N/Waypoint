package io.github.dl4p1n.waypoint.sync

/** Where a listener can be tried: an IP address (never a host name) and a port. */
data class Endpoint(val address: String, val port: Int) {
  override fun toString() = if (':' in address) "[$address]:$port" else "$address:$port"

  companion object {
    /** "192.168.1.20:5281" or "[fd7a::1]:5281", as [toString] writes it. */
    fun parse(text: String): Endpoint? {
      val colon = text.lastIndexOf(':')
      if (colon <= 0) return null
      val host = text.substring(0, colon).removePrefix("[").removeSuffix("]")
      val port = text.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
      return if (Addresses.isLiteral(host)) Endpoint(host, port) else null
    }
  }
}

/** What the phone's network can reach right now: the home network (Wi-Fi or Ethernet), and a VPN such as Tailscale. */
data class NetworkReach(val lan: Boolean, val vpn: Boolean)

object Addresses {
  private val IPV4 = Regex("^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$")
  private val IPV6_CHARS = Regex("^[0-9a-fA-F:.]+$")

  /** Whether [text] is an IPv4 or IPv6 address written out, never a name that would need a lookup. */
  fun isLiteral(text: String): Boolean = IPV4.matches(text) || isIpv6(text)

  private fun isIpv6(text: String): Boolean {
    if (':' !in text || !IPV6_CHARS.matches(text)) return false
    var body = text
    val tail = body.substringAfterLast(':')
    // An IPv4 address at the end stands for the last two groups.
    if ('.' in tail) {
      if (!IPV4.matches(tail)) return false
      body = body.dropLast(tail.length) + "0:0"
    }
    if ('.' in body) return false
    val halves = body.split("::")
    if (halves.size > 2) return false
    val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
    if (groups.any { it.isEmpty() || it.length > 4 }) return false
    return if (halves.size == 2) groups.size <= 7 else groups.size == 8
  }

  /** Tailscale's addresses: 100.64.0.0/10, and its IPv6 range fd7a:115c:a1e0::/48. */
  fun isTailscale(address: String): Boolean {
    if (IPV4.matches(address)) {
      val (a, b) = address.split('.').map { it.toInt() }
      return a == 100 && b in 64..127
    }
    return address.lowercase().startsWith("fd7a:115c:a1e0:")
  }

  /**
   * The order to try a listener's addresses in (docs/design/sync-design.md 2.2), first success wins: the address that worked
   * last, then what mDNS found just now, then the ones from the QR and the member list, home network before Tailscale.
   * Home addresses are only tried on Wi-Fi or Ethernet, and Tailscale ones only while a VPN is up, so the phone
   * doesn't wait on routes that can't work. Each address is tried once.
   */
  fun order(lastGood: Endpoint?, found: List<Endpoint>, listed: List<Endpoint>, reach: NetworkReach): List<Endpoint> {
    fun usable(e: Endpoint) = if (isTailscale(e.address)) reach.vpn else reach.lan
    val listedInOrder = listed.filterNot { isTailscale(it.address) } + listed.filter { isTailscale(it.address) }
    return (listOfNotNull(lastGood) + found + listedInOrder).filter(::usable).distinct()
  }
}
