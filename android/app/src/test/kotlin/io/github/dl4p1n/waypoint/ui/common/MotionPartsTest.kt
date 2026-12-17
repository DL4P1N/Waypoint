package io.github.dl4p1n.waypoint.ui.common

import io.github.dl4p1n.waypoint.find.FoundPage
import io.github.dl4p1n.waypoint.find.FoundTarget
import io.github.dl4p1n.waypoint.find.FoundThing
import io.github.dl4p1n.waypoint.ui.find.FindKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPartsTest {
  @Test
  fun the_first_rows_seen_are_not_new() {
    val arrivals = Arrivals<Long>()
    arrivals.update(listOf(1L, 2L, 3L))
    assertFalse(arrivals.isNew(1L))
    assertFalse(arrivals.isNew(3L))
  }

  @Test
  fun only_a_row_added_since_the_last_change_is_new() {
    val arrivals = Arrivals<Long>()
    arrivals.update(listOf(1L, 2L))
    arrivals.update(listOf(3L, 1L, 2L))
    assertTrue(arrivals.isNew(3L))
    assertFalse(arrivals.isNew(1L))
    assertFalse(arrivals.isNew(2L))
    // The next change makes it an old row.
    arrivals.update(listOf(3L, 1L))
    assertFalse(arrivals.isNew(3L))
  }

  @Test
  fun find_keeps_a_results_key_while_it_stays_found() {
    val milk = FoundThing(FoundPage.Lists, "Milk", "Shopping", FoundTarget.ListEntry(0, 1))
    val eggs = FoundThing(FoundPage.Lists, "Eggs", "Shopping", FoundTarget.ListEntry(0, 2))
    val before = FindKeys.of(listOf(milk, eggs))
    val after = FindKeys.of(listOf(eggs))
    // Typing more took Milk away: Eggs keeps its key, so its row stays rather than being drawn again.
    assertEquals(before[1], after[0])
  }

  @Test
  fun find_gives_repeats_their_own_keys() {
    val bread = FoundThing(FoundPage.Lists, "Bread", "Shopping", FoundTarget.ListEntry(0, 3))
    val keys = FindKeys.of(listOf(bread, bread, bread))
    assertEquals(3, keys.toSet().size)
  }
}
