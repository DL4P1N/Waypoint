package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_t
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_error_domain_dns
import platform.Network.nw_error_domain_posix
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t

/** A connection's state as [ConnectWait] reads it. */
@OptIn(ExperimentalForeignApi::class)
internal fun linkState(state: nw_connection_state_t): LinkState =
  when (state) {
    nw_connection_state_ready -> LinkState.READY
    nw_connection_state_waiting -> LinkState.WAITING
    nw_connection_state_failed -> LinkState.FAILED
    nw_connection_state_cancelled -> LinkState.CANCELLED
    else -> LinkState.OTHER
  }

/** Why Network framework says a connection or a browse is waiting, from the error it gave with the state. */
@OptIn(ExperimentalForeignApi::class)
internal fun waitWhy(error: nw_error_t): WaitWhy {
  if (error == null) return WaitWhy.OTHER
  val code = nw_error_get_error_code(error)
  return when (nw_error_get_error_domain(error)) {
    nw_error_domain_dns -> ConnectWait.whyDns(code)
    nw_error_domain_posix -> ConnectWait.whyPosix(code)
    else -> WaitWhy.OTHER
  }
}
