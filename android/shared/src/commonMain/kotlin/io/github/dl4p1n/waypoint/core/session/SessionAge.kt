package io.github.dl4p1n.waypoint.core.session

import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** When a session left alone is past picking up as it stands, as the PC's Activation.IsStale. */
object SessionAge {
  val STALE_AFTER = 12.hours
  private val OVERNIGHT_GAP = 3.hours
  private const val DAY_TURNS_OVER_MINUTES = 4 * 60L

  /**
   * Half a day with nothing done, or its day is over (at 4 AM) and it's been a few hours. It's paused, not ended, so
   * its place is kept.
   */
  fun isStale(lastActivity: LocalDateTime, now: LocalDateTime): Boolean {
    val gap = now.toInstant(TimeZone.UTC) - lastActivity.toInstant(TimeZone.UTC)
    return gap > STALE_AFTER || (gap > OVERNIGHT_GAP && day(now).isAfter(day(lastActivity)))
  }

  private fun day(at: LocalDateTime) = at.minusMinutes(DAY_TURNS_OVER_MINUTES).date
}
