package io.github.dl4p1n.waypoint.evening

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.LocalDate

/**
 * The day Settings' new shift or day off goes on. It starts on today and moves on with it: a page left open past
 * midnight, or brought back the next day, would add the shift to yesterday otherwise. A day that was picked stays.
 * [clock] is the phone's date.
 */
class ShiftDay(private val clock: () -> LocalDate) {
  /** The shift's [date], and [today] as the page last saw it, for its date picker and its list. */
  data class State(val date: LocalDate, val today: LocalDate)

  private val shown = MutableStateFlow(clock().let { State(it, it) })
  val state: StateFlow<State> = shown.asStateFlow()

  /** A day chosen in the date picker. */
  fun pick(date: LocalDate) {
    shown.update { it.copy(date = date) }
  }

  /** Looks at the phone's date now: each half minute while the page is open, and when the app comes back to the front. */
  fun checkDay() {
    val now = clock()
    shown.update { if (it.today == now) it else State(if (it.date == it.today) now else it.date, now) }
  }
}
