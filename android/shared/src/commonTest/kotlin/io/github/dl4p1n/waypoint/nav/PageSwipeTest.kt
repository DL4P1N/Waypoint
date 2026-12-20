package io.github.dl4p1n.waypoint.nav

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageSwipeTest {
  private val home = 0
  private val todo = 1
  private val budget = 3
  private val fromMore = -1

  @Test
  fun the_frame_between_the_finger_lifting_and_the_fling_is_not_at_rest() {
    assertFalse(PageSwipe.atRest(held = false, moving = false, offsetFraction = 0.3f))
    assertFalse(PageSwipe.atRest(held = false, moving = false, offsetFraction = -0.45f))
    assertTrue(PageSwipe.atRest(held = false, moving = false, offsetFraction = 0f))
  }

  @Test
  fun a_finger_or_a_fling_passing_over_a_page_is_not_at_rest() {
    assertFalse(PageSwipe.atRest(held = true, moving = false, offsetFraction = 0f))
    assertFalse(PageSwipe.atRest(held = false, moving = true, offsetFraction = 0f))
  }

  @Test
  fun a_swipe_is_under_way_while_held_or_flung_but_not_while_the_app_slides_the_pager() {
    assertTrue(PageSwipe.underWay(held = true, swiping = false, moving = false))
    assertTrue(PageSwipe.underWay(held = false, swiping = true, moving = true))
    assertFalse(PageSwipe.underWay(held = false, swiping = false, moving = true))
    assertFalse(PageSwipe.underWay(held = false, swiping = true, moving = false))
  }

  @Test
  fun the_page_swiped_to_becomes_the_page_showing() {
    assertEquals(AfterSwipe.ShowSettled, PageSwipe.whenSettled(settled = todo, showing = home, picked = false))
  }

  @Test
  fun a_swipe_that_falls_back_changes_nothing() {
    assertEquals(AfterSwipe.Stay, PageSwipe.whenSettled(settled = home, showing = home, picked = false))
  }

  @Test
  fun a_page_picked_mid_swipe_wins_over_where_it_settles() {
    assertEquals(AfterSwipe.SlideToPick, PageSwipe.whenSettled(settled = todo, showing = budget, picked = true))
    // The page left, picked again to call the swipe off.
    assertEquals(AfterSwipe.SlideToPick, PageSwipe.whenSettled(settled = todo, showing = home, picked = true))
    // The swipe was going there anyway.
    assertEquals(AfterSwipe.Stay, PageSwipe.whenSettled(settled = todo, showing = todo, picked = true))
  }

  @Test
  fun a_page_of_mores_opened_mid_swipe_stays() {
    assertEquals(AfterSwipe.Stay, PageSwipe.whenSettled(settled = todo, showing = fromMore, picked = false))
    assertEquals(AfterSwipe.Stay, PageSwipe.whenSettled(settled = todo, showing = fromMore, picked = true))
  }

  @Test
  fun a_pager_part_way_to_another_page_is_not_on_the_nearest_one() {
    assertTrue(PageSwipe.isOn(home, page = home, offsetFraction = 0f))
    assertFalse(PageSwipe.isOn(home, page = home, offsetFraction = 0.3f))
    assertFalse(PageSwipe.isOn(home, page = todo, offsetFraction = 0f))
  }

  @Test
  fun more_opening_stops_new_swipes_but_lets_one_under_way_finish() {
    assertTrue(PageSwipe.allowed(free = true, swiping = false))
    assertTrue(PageSwipe.allowed(free = false, swiping = true))
    assertFalse(PageSwipe.allowed(free = false, swiping = false))
  }
}
