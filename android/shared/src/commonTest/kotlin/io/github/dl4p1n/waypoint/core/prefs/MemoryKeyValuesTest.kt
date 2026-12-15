package io.github.dl4p1n.waypoint.core.prefs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryKeyValuesTest {
  @Test
  fun values_read_back_by_type_and_go_away_when_removed() {
    val kv: KeyValues = MemoryKeyValues()
    assertNull(kv.getString("rate"))
    assertFalse(kv.contains("rate"))
    kv.putString("rate", "22.5")
    kv.putInt("commute", 25)
    kv.putLong("seen", 1_765_000_000_000L)
    kv.putBoolean("quiet", true)
    assertEquals("22.5", kv.getString("rate"))
    assertEquals(25, kv.getInt("commute"))
    assertEquals(1_765_000_000_000L, kv.getLong("seen"))
    assertEquals(true, kv.getBoolean("quiet"))
    assertTrue(kv.contains("quiet"))
    kv.remove("quiet")
    assertNull(kv.getBoolean("quiet"))
    assertFalse(kv.getBoolean("quiet", false))
    assertEquals("x", kv.getString("missing", "x"))
  }

  @Test
  fun another_type_reads_as_null() {
    val kv = MemoryKeyValues()
    kv.putString("n", "5")
    assertNull(kv.getInt("n"))
    kv.putInt("n", 5)
    assertNull(kv.getString("n"))
    assertNull(kv.getLong("n"))
    assertEquals(7, kv.getInt("missing", 7))
  }
}
