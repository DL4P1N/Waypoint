package io.github.dl4p1n.waypoint.look

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class TextSizeTest {
  @Test
  fun the_four_sizes_are_the_pcs_names_and_scales() {
    assertEquals(
      listOf(Triple("small", "Small", 0.9f), Triple("normal", "Normal", 1f), Triple("large", "Large", 1.15f), Triple("extra_large", "Extra large", 1.3f)),
      TextSize.entries.map { Triple(it.key, it.label, it.scale) },
    )
  }

  @Test
  fun it_is_normal_until_picked_and_then_remembered() {
    val prefs = MemoryKeyValues()
    assertEquals(TextSize.Normal, TextSize.saved(prefs))
    for (size in TextSize.entries) {
      TextSize.save(prefs, size)
      assertEquals(size, TextSize.saved(prefs))
      assertEquals(size.key, prefs.getString("text_size"))
    }
  }

  @Test
  fun a_size_this_version_does_not_know_is_normal() {
    for (saved in listOf("", "huge", "1.3")) assertEquals(TextSize.Normal, TextSize.saved(MemoryKeyValues().apply { putString("text_size", saved) }))
  }

  @Test
  fun it_is_not_one_of_the_looks_synced_preferences() {
    assertFalse(TextSize.KEY in LookSync.KEYS)
  }
}
