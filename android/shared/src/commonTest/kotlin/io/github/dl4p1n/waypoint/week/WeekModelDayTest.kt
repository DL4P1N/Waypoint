package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** Week's week when the app is left open or in the back while the week turns. All made up. */
class WeekModelDayTest {
  private val zone = TimeZone.of("America/Chicago")
  private val thisSunday = LocalDate(2026, 12, 6)
  private val nextSunday = LocalDate(2026, 12, 13)
  private var now = LocalDateTime(2026, 12, 12, 22, 0, 0)

  @Test
  fun a_page_left_on_this_week_shows_the_new_week_once_the_week_has_turned() = withModel { model ->
    assertEquals(thisSunday, model.state.value.start)
    // Saturday night in the back, opened again on Sunday morning.
    now = LocalDateTime(2026, 12, 13, 8, 0, 0)
    model.checkDay()
    assertEquals(nextSunday, shown(model, nextSunday))
  }

  @Test
  fun a_new_day_in_the_same_week_leaves_the_page_where_it_is() = withModel { model ->
    now = LocalDateTime(2026, 12, 12, 23, 59, 0)
    model.checkDay()
    assertEquals(thisSunday, model.state.value.start)
  }

  @Test
  fun a_week_someone_went_to_stays_on_show_when_the_week_turns() = withModel { model ->
    model.previous()
    val lastSunday = LocalDate(2026, 11, 29)
    assertEquals(lastSunday, shown(model, lastSunday))
    now = LocalDateTime(2026, 12, 13, 8, 0, 0)
    model.checkDay()
    assertEquals(lastSunday, model.state.value.start)
    // This week is the new one now, and a page on it moves on with the next turn.
    model.thisWeek()
    assertEquals(nextSunday, shown(model, nextSunday))
    now = LocalDateTime(2026, 12, 20, 8, 0, 0)
    model.checkDay()
    assertEquals(LocalDate(2026, 12, 20), shown(model, LocalDate(2026, 12, 20)))
  }

  private suspend fun shown(model: WeekModel, start: LocalDate): LocalDate = withTimeout(5_000) { model.state.first { it.start == start }.start }

  private fun withModel(block: suspend (WeekModel) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = WeekStore(db, SharedFiles.rules, { now }, { zone })
        val model = WeekModel(store, CoroutineScope(coroutineContext + job), times = flowOf(now))
        try {
          block(model)
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
