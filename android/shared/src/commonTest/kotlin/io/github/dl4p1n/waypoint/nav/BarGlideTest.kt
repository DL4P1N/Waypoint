package io.github.dl4p1n.waypoint.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BarGlideTest {
  private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, 0.0001f)

  @Test
  fun a_finger_over_an_items_middle_is_on_that_item() {
    // Five slots of 100: the middles are at 50, 150, 250, 350 and 450.
    near(0f, BarGlide.slotAt(50f, 500f, 5))
    near(2f, BarGlide.slotAt(250f, 500f, 5))
    near(4f, BarGlide.slotAt(450f, 500f, 5))
  }

  @Test
  fun a_finger_between_two_items_is_partway() {
    near(1.5f, BarGlide.slotAt(200f, 500f, 5))
    near(0.25f, BarGlide.slotAt(75f, 500f, 5))
  }

  @Test
  fun a_finger_past_the_ends_stays_on_the_end_items() {
    near(0f, BarGlide.slotAt(10f, 500f, 5))
    near(0f, BarGlide.slotAt(-80f, 500f, 5))
    near(4f, BarGlide.slotAt(499f, 500f, 5))
    near(4f, BarGlide.slotAt(900f, 500f, 5))
  }

  @Test
  fun a_bar_not_laid_out_yet_is_on_the_first_item() {
    near(0f, BarGlide.slotAt(200f, 0f, 5))
    near(0f, BarGlide.slotAt(200f, 500f, 1))
  }

  @Test
  fun the_nearest_item_rounds_halfway_up_and_stays_on_the_bar() {
    assertEquals(1, BarGlide.nearest(1.49f, 5))
    assertEquals(2, BarGlide.nearest(1.5f, 5))
    assertEquals(2, BarGlide.nearest(1.6f, 5))
    assertEquals(3, BarGlide.nearest(2.5f, 5))
    assertEquals(0, BarGlide.nearest(-3f, 5))
    assertEquals(4, BarGlide.nearest(9f, 5))
  }

  @Test
  fun a_half_swipe_puts_the_line_halfway() {
    near(0.5f, BarGlide.pagerPosition(0, 0.5f, 4))
    near(1.75f, BarGlide.pagerPosition(2, -0.25f, 4))
    // Pulling past the first or last page doesn't run the line off them.
    near(0f, BarGlide.pagerPosition(0, -0.3f, 4))
    near(3f, BarGlide.pagerPosition(3, 0.4f, 4))
  }

  @Test
  fun reduced_motion_puts_the_line_on_an_item_instead_of_between() {
    near(1.4f, BarGlide.shownPosition(1.4f, 5, reduceMotion = false))
    near(1f, BarGlide.shownPosition(1.4f, 5, reduceMotion = true))
    near(2f, BarGlide.shownPosition(1.6f, 5, reduceMotion = true))
  }

  @Test
  fun the_line_is_centred_under_its_slot() {
    near(14f, BarGlide.lineStart(0f, 100f))
    near(214f, BarGlide.lineStart(2f, 100f))
    near(72f, BarGlide.lineWidth(100f))
    // Centred: as much room on each side.
    val start = BarGlide.lineStart(1f, 100f)
    near(200f - (start + BarGlide.lineWidth(100f)), start - 100f)
  }

  @Test
  fun the_label_shows_while_fresh_then_goes() {
    assertEquals(2, BarGlide.labelFor(highlighted = 2, current = 0, fresh = true, reduceMotion = false))
    assertNull(BarGlide.labelFor(highlighted = 2, current = 2, fresh = false, reduceMotion = false))
  }

  @Test
  fun with_reduced_motion_the_current_pages_label_stays() {
    assertEquals(1, BarGlide.labelFor(highlighted = 1, current = 1, fresh = false, reduceMotion = true))
    assertEquals(3, BarGlide.labelFor(highlighted = 3, current = 1, fresh = true, reduceMotion = true))
  }

  @Test
  fun a_label_stays_for_its_hold_and_no_longer() {
    assertTrue(BarGlide.stillFresh(0))
    assertTrue(BarGlide.stillFresh(BarGlide.LABEL_HOLD_MS - 1))
    assertFalse(BarGlide.stillFresh(BarGlide.LABEL_HOLD_MS))
    assertFalse(BarGlide.stillFresh(-1))
  }
}
