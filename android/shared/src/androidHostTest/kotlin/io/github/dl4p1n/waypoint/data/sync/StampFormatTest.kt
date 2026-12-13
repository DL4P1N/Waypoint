package io.github.dl4p1n.waypoint.data.sync

import kotlin.test.Test
import kotlin.test.assertEquals

/** Stamp.format writes what String.format("%013d-%04x-%s") wrote before it moved to shared code, odd values too. */
class StampFormatTest {
  @Test
  fun writesAsStringFormatDid() {
    for (wall in listOf(0L, 1L, 1796751600000L, 9_999_999_999_999L, 99_999_999_999_999L, -1L, -1796751600000L)) {
      for (counter in listOf(0, 1, 15, 255, 0xffff, 0x10000, -1)) {
        val java = String.format(java.util.Locale.ROOT, "%013d-%04x-%s", wall, counter, "3f2a9c1b")
        assertEquals(java, Stamp.format(wall, counter, "3f2a9c1b"), "$wall $counter")
      }
    }
  }
}
