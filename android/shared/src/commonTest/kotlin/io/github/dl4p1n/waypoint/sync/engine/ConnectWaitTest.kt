package io.github.dl4p1n.waypoint.sync.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** When the iPhone's connection gives up (NwConnector), and what it says when it does. */
class ConnectWaitTest {
  @Test
  fun waiting_for_the_local_network_question_keeps_waiting() {
    assertEquals(ConnectStep.WAIT, ConnectWait.step(LinkState.WAITING, WaitWhy.LOCAL_NETWORK, pinRefused = false))
    assertEquals(ConnectStep.WAIT, ConnectWait.step(LinkState.WAITING, WaitWhy.OTHER, pinRefused = false))
    assertEquals(ConnectStep.WAIT, ConnectWait.step(LinkState.OTHER, WaitWhy.OTHER, pinRefused = false))
  }

  @Test
  fun ready_is_ready_and_failed_gives_up_at_once() {
    assertEquals(ConnectStep.READY, ConnectWait.step(LinkState.READY, WaitWhy.OTHER, pinRefused = false))
    assertEquals(ConnectStep.FAIL, ConnectWait.step(LinkState.FAILED, WaitWhy.OTHER, pinRefused = false))
    assertEquals(ConnectStep.FAIL, ConnectWait.step(LinkState.CANCELLED, WaitWhy.LOCAL_NETWORK, pinRefused = false))
  }

  @Test
  fun a_refused_pin_or_nobody_there_gives_up_without_waiting_out_the_time() {
    assertEquals(ConnectStep.FAIL, ConnectWait.step(LinkState.WAITING, WaitWhy.OTHER, pinRefused = true))
    assertEquals(ConnectStep.FAIL, ConnectWait.step(LinkState.WAITING, WaitWhy.NOT_THERE, pinRefused = false))
  }

  @Test
  fun error_codes_are_read_as_darwin_numbers_them() {
    assertEquals(WaitWhy.LOCAL_NETWORK, ConnectWait.whyDns(-65570))
    assertEquals(WaitWhy.OTHER, ConnectWait.whyDns(-65554))
    assertEquals(WaitWhy.NOT_THERE, ConnectWait.whyPosix(61)) // ECONNREFUSED
    assertEquals(WaitWhy.NOT_THERE, ConnectWait.whyPosix(60)) // ETIMEDOUT
    assertEquals(WaitWhy.NOT_THERE, ConnectWait.whyPosix(64)) // EHOSTDOWN
    // Network unreachable may be a Local Network refusal, so it waits out the time.
    assertEquals(WaitWhy.OTHER, ConnectWait.whyPosix(51))
    assertEquals(WaitWhy.OTHER, ConnectWait.whyPosix(65))
  }

  @Test
  fun giving_up_says_wrong_pc_then_local_network_then_unreachable() {
    assertIs<PinMismatch>(ConnectWait.failure(pinRefused = true, lastWait = WaitWhy.LOCAL_NETWORK, words = "x"))
    assertIs<LocalNetworkDenied>(ConnectWait.failure(pinRefused = false, lastWait = WaitWhy.LOCAL_NETWORK, words = "x"))
    val plain = ConnectWait.failure(pinRefused = false, lastWait = null, words = "Timed out connecting")
    assertTrue(plain !is PinMismatch && plain !is LocalNetworkDenied)
    assertEquals("Timed out connecting", plain.message)
  }
}
