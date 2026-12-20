package io.github.dl4p1n.waypoint

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The debug build's receivers can empty the database, so only adb and the app itself may reach them. */
class DebugReceiversTest {
  @Test
  fun every_debug_receiver_asks_for_a_permission_only_adb_holds() {
    val receivers = Regex("<receiver\\s[^>]*>").findAll(File("src/debug/AndroidManifest.xml").readText()).map { it.value }.toList()
    assertEquals(4, receivers.size)
    assertTrue(receivers.all { "android:permission=\"android.permission.DUMP\"" in it })
  }
}
