package io.github.dl4p1n.waypoint.sync

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The host's side of the Doze check with the debug build's HandOffProbeReceiver: a stand-in PC listener on this
 * computer, which the emulator reaches as 10.0.2.2, so the phone's ask goes through its real network and Doze's
 * limits, not loopback. It only runs when WAYPOINT_HOST_LISTENER is set to how many seconds to listen:
 *
 *   WAYPOINT_HOST_LISTENER=300 ./gradlew testDebugUnitTest --tests '*HostListenerForDozeTest*'
 *
 * Then, with the debug app installed: adb shell dumpsys battery unplug; adb shell dumpsys deviceidle force-idle; arm
 * the probe (see HandOffProbeReceiver) with this listener's pin. It knows the made-up phone from sync/vectors/session,
 * answers pc to every ring, and passes if one came.
 */
class HostListenerForDozeTest {
  @Test
  fun answers_rings_from_the_emulator() {
    val seconds = System.getenv("WAYPOINT_HOST_LISTENER")?.toLongOrNull()
    assumeTrue(seconds != null)
    FakeListener(javaClass.getResourceAsStream("/fake-listener.p12")!!, port = PORT).use { listener ->
      listener.know(PHONE, PairCrypto.unhex(PHONE_KEY_HEX))
      println("Listening on 127.0.0.1:$PORT with pin ${B64.encode(listener.fingerprint)}")
      Thread.sleep(seconds!! * 1_000)
      println("Heard: " + listener.heard.map { it.text("type") })
      assertTrue("No ring reached the listener", listener.heard.any { it.text("type") == "ring" })
    }
  }

  companion object {
    /** Made up, and the same in HandOffProbeReceiver. */
    const val PORT = 52811
    const val PHONE = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
    const val PHONE_KEY_HEX = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
  }
}
