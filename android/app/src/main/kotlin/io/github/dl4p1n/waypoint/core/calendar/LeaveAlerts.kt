package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.LeaveMoment
import io.github.dl4p1n.waypoint.calendar.TimeToLeave
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.home.HomeGlance
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinTimeZone

/*
 * Time to leave and the top bar's words, on the shared Commitment (calendar/Commitments.kt in the shared module), whose
 * start and end are instants: the words read them in [ZoneId], the phone's zone unless one is passed.
 */

/** When [this] instant is in [zone]. */
private fun kotlin.time.Instant.local(zone: ZoneId): LocalDateTime = LocalDateTime.ofInstant(toJavaInstant(), zone)

/** The shared stage (calendar/TimeToLeave.kt), under its Android name. */
typealias LeaveStage = io.github.dl4p1n.waypoint.calendar.LeaveStage

/** One Time to leave alert to show. [key] is the same for the same alert on every check, so it's shown once. */
data class LeaveAlert(val commitment: Commitment, val stage: LeaveStage, val at: Instant, val zone: ZoneId = ZoneId.systemDefault()) {
  /** The shared alert's key, which [LeaveAlerts.due] checks against what was sent. */
  val key: String get() = LeaveMoment(commitment, stage, at.toKotlinInstant()).key

  val title: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningTitle(commitment) else LeaveAlerts.LEAVE_TITLE

  val text: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningText(commitment, zone) else LeaveAlerts.leaveText(commitment)
}

/**
 * Time to leave on java.time, for the alarm that checks as the phone wakes: the shared [TimeToLeave] (the iPhone sets
 * the same alerts ahead), which has the rules. A heads-up 15 minutes before it's time to leave, then "Time to leave";
 * a work shift never gets one, since the user works from home.
 */
object LeaveAlerts {
  const val WARNING_MINUTES = TimeToLeave.WARNING_MINUTES.toLong()
  const val LEAVE_TITLE = TimeToLeave.LEAVE_TITLE

  fun warningTitle(c: Commitment) = TimeToLeave.warningTitle(c)

  /** "Leave by 12:45 PM. ABC 100" */
  fun warningText(c: Commitment, zone: ZoneId = ZoneId.systemDefault()): String = TimeToLeave.warningText(c, zone.toKotlinTimeZone())

  /** "CS 101, ABC 100" */
  fun leaveText(c: Commitment): String = TimeToLeave.leaveText(c)

  fun eligible(c: Commitment) = TimeToLeave.eligible(c)

  private fun LeaveMoment.alert(zone: ZoneId) = LeaveAlert(commitment, stage, at.toJavaInstant(), zone)

  /** Every stage of each eligible commitment, with when it's due. */
  fun stages(commitments: List<Commitment>, zone: ZoneId = ZoneId.systemDefault()): List<LeaveAlert> = TimeToLeave.stages(commitments).map { it.alert(zone) }

  /**
   * What to show now: for each commitment that hasn't started, its latest stage that's due and not yet [sent]. A
   * heads-up that was missed isn't shown once it's time to leave. [busy] holds back a heads-up while something else is
   * going on, as on the PC.
   */
  fun due(commitments: List<Commitment>, now: Instant, sent: Set<String>, busy: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): List<LeaveAlert> =
    TimeToLeave.due(commitments, now.toKotlinInstant(), sent, busy).map { it.alert(zone) }

  /** When the next alert after [now] is due, for the alarm. */
  fun nextAt(commitments: List<Commitment>, now: Instant, sent: Set<String>): Instant? = TimeToLeave.nextAt(commitments, now.toKotlinInstant(), sent)?.toJavaInstant()

  /** Today's and tomorrow's commitments, which are all an alert can be for. */
  fun upcoming(commitments: Commitments, today: LocalDate): List<Commitment> = TimeToLeave.upcoming(commitments, today.toKotlinLocalDate())
}

/** The top bar's next commitment (gap #42, plan 5): "Next: CS 101, today 1:00 PM" over "ABC 100  ·  Leave by 12:45 PM". */
object NextCommitmentWords {
  fun title(c: Commitment, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): String {
    val start = c.start.local(zone)
    return "Next: ${c.title}, ${day(start.toLocalDate(), now.toLocalDate())} ${Formats.time(start.toLocalTime())}"
  }

  /** The place, and Leave by only with leave alerts on. Null when there's neither. */
  fun detail(c: Commitment, zone: ZoneId = ZoneId.systemDefault()): String? {
    val leave = if (LeaveAlerts.eligible(c) && c.leaveAlerts) TimeToLeave.leaveBy(c, zone.toKotlinTimeZone()) else null
    return listOfNotNull(c.place?.trim()?.takeIf { it.isNotEmpty() }, leave).joinToString("  ·  ").ifEmpty { null }
  }

  /** To do's figure for it: the start time ("2:00 PM") as the number. The shared HomeGlance's words. */
  fun figureTime(c: Commitment, zone: ZoneId = ZoneId.systemDefault()): String =
    HomeGlance.commitmentNext(c, LocalDateTime.ofInstant(c.start.toJavaInstant(), zone).toKotlinLocalDateTime(), zone.toKotlinTimeZone()).time

  /** The figure's label: "next: CS 101", the day when it isn't today, and Leave by only with leave alerts on. */
  fun figureLabel(c: Commitment, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): String =
    HomeGlance.commitmentNext(c, now.toKotlinLocalDateTime(), zone.toKotlinTimeZone()).label

  /** "today", "tomorrow", a weekday for 2 to 6 days ahead, then "Mon, Dec 14". The shared HomeGlance's words. */
  fun day(date: LocalDate, today: LocalDate): String = HomeGlance.day(date.toKotlinLocalDate(), today.toKotlinLocalDate())
}
