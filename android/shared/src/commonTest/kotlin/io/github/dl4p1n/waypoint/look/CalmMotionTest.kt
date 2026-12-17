package io.github.dl4p1n.waypoint.look

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CalmMotionTest {
  private val all =
    listOf(
      CalmMotion.PRESS_IN_MS,
      CalmMotion.PRESS_OUT_MS,
      CalmMotion.QUICK_MS,
      CalmMotion.ROW_MS,
      CalmMotion.FADE_MS,
      CalmMotion.PAGE_MS,
      CalmMotion.SLIDE_MS,
    )

  @Test
  fun everything_takes_between_120_and_250_ms() {
    all.forEach { assertTrue(it in CalmMotion.MIN_MS..CalmMotion.MAX_MS, "$it ms") }
  }

  @Test
  fun the_numbers_are_the_looks() {
    assertEquals(120, CalmMotion.PRESS_IN_MS)
    assertEquals(200, CalmMotion.PRESS_OUT_MS)
    assertEquals(180, CalmMotion.ROW_MS)
    assertEquals(240, CalmMotion.PAGE_MS)
    assertEquals(10, CalmMotion.PAGE_SLIDE_DP)
    assertEquals(6, CalmMotion.SETTLE_DP)
    assertEquals(0.98f, CalmMotion.OPEN_FROM_SCALE)
  }

  @Test
  fun reduced_motion_lands_at_once() {
    all.forEach {
      assertEquals(0, CalmMotion.millis(it, reduced = true))
      assertEquals(it, CalmMotion.millis(it, reduced = false))
    }
  }

  @Test
  fun a_removed_row_stays_where_it_was_while_it_folds() {
    assertEquals(listOf("a", "b", "c"), CalmMotion.withLeaving(listOf("a", "b", "c"), listOf("a", "c")))
    assertEquals(listOf("a", "b", "c"), CalmMotion.withLeaving(listOf("a", "b", "c"), listOf("b", "c")))
    assertEquals(listOf("a", "b", "c"), CalmMotion.withLeaving(listOf("a", "b", "c"), listOf("a", "b")))
  }

  @Test
  fun several_rows_fold_at_once_in_their_order() {
    assertEquals(listOf("a", "b", "c", "d"), CalmMotion.withLeaving(listOf("a", "b", "c", "d"), listOf("d")))
    assertEquals(listOf("a", "b", "c", "d", "e"), CalmMotion.withLeaving(listOf("a", "b", "c", "d"), listOf("a", "c", "e")))
    assertEquals(listOf("a", "b", "c", "d", "e"), CalmMotion.withLeaving(listOf("a", "b", "c", "d"), listOf("a", "c", "d", "e")))
    assertEquals(emptyList(), CalmMotion.withLeaving(emptyList<String>(), emptyList()))
    assertEquals(listOf("x", "y"), CalmMotion.withLeaving(listOf("x", "y"), emptyList()))
  }

  @Test
  fun new_rows_come_in_where_they_belong() {
    assertEquals(listOf("a", "n", "b"), CalmMotion.withLeaving(listOf("a", "b"), listOf("a", "n", "b")))
    assertEquals(listOf("n", "a"), CalmMotion.withLeaving(emptyList(), listOf("n", "a")))
  }
}
