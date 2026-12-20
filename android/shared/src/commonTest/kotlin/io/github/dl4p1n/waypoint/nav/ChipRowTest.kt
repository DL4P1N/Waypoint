package io.github.dl4p1n.waypoint.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChipRowTest {
  private fun scrollTo(start: Int, end: Int, scroll: Int) = ChipRow.scrollTo(start, end, margin = 16, scroll = scroll, viewport = 400, max = 600)

  @Test
  fun a_chip_already_in_view_moves_nothing() {
    assertNull(scrollTo(start = 16, end = 116, scroll = 0))
    assertNull(scrollTo(start = 300, end = 384, scroll = 0))
  }

  @Test
  fun a_chip_past_either_edge_comes_in_with_room_beside_it() {
    assertEquals(116, scrollTo(start = 400, end = 500, scroll = 0))
    assertEquals(84, scrollTo(start = 100, end = 200, scroll = 300))
  }

  @Test
  fun the_row_never_goes_past_its_ends() {
    assertEquals(0, scrollTo(start = 10, end = 110, scroll = 200))
    assertEquals(600, scrollTo(start = 900, end = 1000, scroll = 0))
    assertNull(scrollTo(start = 900, end = 1000, scroll = 600), "already at the end")
  }

  @Test
  fun a_row_not_laid_out_yet_waits() {
    assertNull(ChipRow.scrollTo(start = 500, end = 600, margin = 16, scroll = 0, viewport = 0, max = 0))
  }
}
