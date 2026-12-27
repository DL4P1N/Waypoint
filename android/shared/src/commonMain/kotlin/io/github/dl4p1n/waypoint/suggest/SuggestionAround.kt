package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.evening.BedtimeSchedule
import io.github.dl4p1n.waypoint.evening.StoredEveningCalendar
import io.github.dl4p1n.waypoint.evening.WorkShift
import io.github.dl4p1n.waypoint.waiting.toWaiting
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** What the suggestion reads besides the items. */
class SuggestionAround(
  private val db: WaypointDatabase,
  private val shifts: suspend (LocalDate) -> List<WorkShift>,
  private val bedtime: suspend () -> BedtimeSchedule,
  private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
  fun changes(): Flow<Set<String>> = db.invalidationTracker.createFlow("waiting_on", "regular_schedule", "calendar_occurrences", "calendars", "work_hours", "work_dates", "preferences")

  /**
   * Whether tonight's wind-down is on at [now], when the card steps aside, as on the PC: a night before class or work,
   * with Bedtime reminders on, from the first stage until an hour after bedtime.
   */
  suspend fun windingDown(now: LocalDateTime): Boolean = bedtime().windDown(now) != null

  /**
   * The items waiting on someone whose follow-up day hasn't come, which nothing picks, as the PC's
   * WithoutQuietWaiting. They still show on the Waiting on filter and in search.
   */
  suspend fun quiet(today: LocalDate): Set<Long> = db.waiting().open().map { it.toWaiting() }.filterNot { it.isDue(today) }.map { it.itemId }.toSet()

  /**
   * What work stops for around [now], as the PC's NextAction.Commitments takes it: the regular schedule, from the time
   * to set off; the calendars' classes, shifts, appointments and exams; and the work hours, from the time to leave.
   * A day either side is read, for what runs past midnight. Typed events and exams are added by NextAction itself.
   */
  suspend fun busy(now: LocalDateTime): List<Busy> {
    val zone = zone()
    val days = listOf(now.date.minusDays(1), now.date, now.date.plusDays(1))
    val commitments = StoredEveningCalendar(db).commitments(days.first(), days.last(), zone)
    val scheduled =
      days.flatMap { commitments.on(it) }.map { c ->
        // What's on the regular schedule, the calendar's event standing in for it too, starts when it's time to set off.
        val regular = c.source == CommitmentSource.Regular || c.entryId != null
        val starts = if (regular) c.start - c.travelMinutes.minutes else c.start
        val ends = if (c.end > c.start) c.end else c.start + 1.hours
        // Called what it is, as on the PC: a class, work, the exam, or else its own name.
        val label =
          when (c.type) {
            EventType.Class -> "class"
            EventType.Shift -> "work"
            else -> NextAction.eventLabel(c.title, exam = c.type == EventType.Exam)
          }
        Busy(starts.toLocalDateTime(zone), ends.toLocalDateTime(zone), label)
      }
    return scheduled + days.flatMap { shifts(it) }.map { Busy(it.leaveAt, it.ends, "work") }
  }
}
