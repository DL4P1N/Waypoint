package io.github.dl4p1n.waypoint.sync.engine

/** A connection attempt's state as the iPhone's Network framework reports it, cut down to what the phone acts on. */
enum class LinkState {
  READY,
  WAITING,
  FAILED,
  CANCELLED,
  OTHER,
}

/** Why a connection or a Bonjour browse says it's waiting. */
enum class WaitWhy {
  /** iOS's Local Network permission: its question is still up, or it's turned off for Waypoint. */
  LOCAL_NETWORK,

  /** Nobody is at that address: the connection was refused or timed out. */
  NOT_THERE,

  /** Anything else, or no reason given. */
  OTHER,
}

/** What to do with a state change: the connection is up, keep waiting for it, or give up on this address now. */
enum class ConnectStep {
  READY,
  WAIT,
  FAIL,
}

/**
 * When the iPhone gives up on a connection (NwConnector), kept here so it's tested. A connection waits while iOS asks
 * the person about Local Network (the first connection on a fresh install), and carries on by itself once they allow
 * it, so waiting is not a failure: the phone waits until its own time limit. It gives up early only when the attempt
 * failed, the certificate wasn't the pinned one, or the address plainly has nobody there (refused or timed out), so a
 * sync that tries an old address still moves on at once.
 */
object ConnectWait {
  fun step(state: LinkState, why: WaitWhy, pinRefused: Boolean): ConnectStep =
    when (state) {
      LinkState.READY -> ConnectStep.READY
      LinkState.FAILED, LinkState.CANCELLED -> ConnectStep.FAIL
      LinkState.WAITING -> if (pinRefused || why == WaitWhy.NOT_THERE) ConnectStep.FAIL else ConnectStep.WAIT
      LinkState.OTHER -> ConnectStep.WAIT
    }

  /** The error for a connection that didn't come up: the pin first, then Local Network, then plain unreachable. */
  fun failure(pinRefused: Boolean, lastWait: WaitWhy?, words: String): ConnectionError =
    when {
      pinRefused -> PinMismatch()
      lastWait == WaitWhy.LOCAL_NETWORK -> LocalNetworkDenied()
      else -> ConnectionError(words)
    }

  /** A DNS-domain error code: PolicyDenied is how iOS says Local Network isn't allowed (yet). */
  fun whyDns(code: Int): WaitWhy = if (code == DNS_POLICY_DENIED) WaitWhy.LOCAL_NETWORK else WaitWhy.OTHER

  /** A POSIX-domain error code, as Darwin numbers them. */
  fun whyPosix(code: Int): WaitWhy = if (code in NOT_THERE_CODES) WaitWhy.NOT_THERE else WaitWhy.OTHER

  /** kDNSServiceErr_PolicyDenied. */
  const val DNS_POLICY_DENIED = -65570

  /**
   * ETIMEDOUT (60), ECONNREFUSED (61) and EHOSTDOWN (64) on Darwin. Unreachable-network codes aren't here: iOS may
   * report a Local Network refusal that way, and the phone only tries addresses its network can reach anyway.
   */
  private val NOT_THERE_CODES = setOf(60, 61, 64)
}
