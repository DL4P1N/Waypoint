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

  @Test
  fun the_pick_and_the_phones_own_size_together_stop_at_twice_the_size() {
    // At the phone's usual sizes the pick is what it says.
    for (size in TextSize.entries) assertEquals(size.scale, size.onPhone(1f))
    assertEquals(1.3f, TextSize.ExtraLarge.onPhone(1.5f))
    // At the iPhone's largest accessibility size, 1.8, the two together stop at 2.
    assertEquals(2f, 1.8f * TextSize.ExtraLarge.onPhone(1.8f), 0.001f)
    assertEquals(2f, 1.8f * TextSize.Large.onPhone(1.8f), 0.001f)
    // Smaller still makes it smaller, Normal leaves it alone, and the phone's own size is never cut.
    assertEquals(0.9f, TextSize.Small.onPhone(1.8f))
    assertEquals(1f, TextSize.Normal.onPhone(1.8f))
    assertEquals(1f, TextSize.ExtraLarge.onPhone(2.5f))
  }
}
