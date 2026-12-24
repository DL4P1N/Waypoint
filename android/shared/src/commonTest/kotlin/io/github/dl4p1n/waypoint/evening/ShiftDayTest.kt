package io.github.dl4p1n.waypoint.evening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate

/** The day Settings' new shift goes on, when the page is left open or in the back while the day turns. All made up. */
class ShiftDayTest {
  private val tuesday = LocalDate(2026, 12, 8)
  private val wednesday = LocalDate(2026, 12, 9)
  private val friday = LocalDate(2026, 12, 11)
  private var today = tuesday
  private val day = ShiftDay { today }

  @Test
  fun it_starts_on_today() {
    assertEquals(ShiftDay.State(date = tuesday, today = tuesday), day.state.value)
    day.checkDay()
    assertEquals(ShiftDay.State(date = tuesday, today = tuesday), day.state.value)
  }

  @Test
  fun a_page_left_open_past_midnight_moves_on_to_the_new_day() {
    today = wednesday
    day.checkDay()
    assertEquals(ShiftDay.State(date = wednesday, today = wednesday), day.state.value)
  }

  @Test
  fun a_page_brought_back_days_later_is_on_that_day() {
    today = friday
    day.checkDay()
    assertEquals(friday, day.state.value.date)
  }

  @Test
  fun a_day_that_was_picked_stays_when_the_day_turns() {
    day.pick(friday)
    today = wednesday
    day.checkDay()
    assertEquals(ShiftDay.State(date = friday, today = wednesday), day.state.value)
  }

  @Test
  fun picking_today_again_goes_back_to_following_it() {
    day.pick(friday)
    day.pick(tuesday)
    today = wednesday
    day.checkDay()
    assertEquals(wednesday, day.state.value.date)
  }
}
