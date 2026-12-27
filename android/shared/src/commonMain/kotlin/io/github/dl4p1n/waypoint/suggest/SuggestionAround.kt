package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.evening.WorkShift
import io.github.dl4p1n.waypoint.waiting.toWaiting
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** What the suggestion reads besides the items. */
class SuggestionAround(
  private val db: WaypointDatabase,
  private val shifts: suspend (LocalDate) -> List<WorkShift>,
  private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
  fun changes(): Flow<Set<String>> = db.invalidationTracker.createFlow("waiting_on", "regular_schedule", "calendar_occurrences", "calendars", "work_hours", "work_dates", "preferences")

  /**
   * The items waiting on someone whose follow-up day hasn't come, which nothing picks, as the PC's
   * WithoutQuietWaiting. They still show on the Waiting on filter and in search.
   */
  suspend fun quiet(today: LocalDate): Set<Long> = db.waiting().open().map { it.toWaiting() }.filterNot { it.isDue(today) }.map { it.itemId }.toSet()

  suspend fun busy(now: LocalDateTime): List<Busy> = emptyList()
}
