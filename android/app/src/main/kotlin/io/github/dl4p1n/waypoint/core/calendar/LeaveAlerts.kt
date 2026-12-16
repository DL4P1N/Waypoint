package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.home.HomeGlance
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.time.toJavaInstant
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

enum class LeaveStage {
  /** "{Title} coming up", 15 minutes before it's time to leave. */
  Warning,

  /** "Time to leave". */
  LeaveNow,
}

/** One Time to leave alert to show. [key] is the same for the same alert on every check, so it's shown once. */
data class LeaveAlert(val commitment: Commitment, val stage: LeaveStage, val at: Instant, val zone: ZoneId = ZoneId.systemDefault()) {
  val key: String get() = "${commitment.ref}@${commitment.start.toJavaInstant()}/${stage.name}"

  val title: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningTitle(commitment) else LeaveAlerts.LEAVE_TITLE

  val text: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningText(commitment, zone) else LeaveAlerts.leaveText(commitment)
}

/**
 * Time to leave, as the PC's ClassAlertTracker for any commitment with leave alerts on (docs/general-calendar-plan.md
 * 2.7): a heads-up 15 minutes before it's time to leave, then "Time to leave". Each is shown once. A work shift never
 * gets one: the user works from home. Nothing is shown once the commitment has started.
 */
object LeaveAlerts {
  const val WARNING_MINUTES = 15L
  const val LEAVE_TITLE = "Time to leave"

  fun warningTitle(c: Commitment) = "${c.title} coming up"

  /** "Leave by 12:45 PM. ABC 100" */
  fun warningText(c: Commitment, zone: ZoneId = ZoneId.systemDefault()): String {
    val leave = c.leaveBy?.let { "Leave by ${Formats.time(it.local(zone).toLocalTime())}." } ?: ""
    return listOf(leave, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
  }

  /** "CS 101, ABC 100" */
  fun leaveText(c: Commitment): String = listOf(c.title, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")

  fun eligible(c: Commitment) = c.leaveBy != null && c.type != EventType.Shift

  /** Every stage of each eligible commitment, with when it's due. */
  fun stages(commitments: List<Commitment>, zone: ZoneId = ZoneId.systemDefault()): List<LeaveAlert> =
    commitments.filter(::eligible).flatMap { c ->
      val leave = c.leaveBy!!.toJavaInstant()
      listOf(LeaveAlert(c, LeaveStage.Warning, leave.minus(WARNING_MINUTES, ChronoUnit.MINUTES), zone), LeaveAlert(c, LeaveStage.LeaveNow, leave, zone))
    }

  /**
   * What to show now: for each commitment that hasn't started, its latest stage that's due and not yet [sent]. A
   * heads-up that was missed isn't shown once it's time to leave. [busy] holds back a heads-up while something else is
   * going on, as on the PC.
   */
  fun due(commitments: List<Commitment>, now: Instant, sent: Set<String>, busy: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): List<LeaveAlert> =
    stages(commitments, zone)
      .filter { it.commitment.start.toJavaInstant().isAfter(now) && !it.at.isAfter(now) }
      .groupBy { it.commitment.ref to it.commitment.start }
      .mapNotNull { (_, alerts) -> alerts.maxByOrNull { it.stage.ordinal } }
      .filter { it.key !in sent && !(busy && it.stage == LeaveStage.Warning) }
      .filterNot { alert -> alert.stage == LeaveStage.Warning && sent.contains(alert.key.replace("/Warning", "/LeaveNow")) }

  /** When the next alert after [now] is due, for the alarm. */
  fun nextAt(commitments: List<Commitment>, now: Instant, sent: Set<String>): Instant? =
    stages(commitments).filter { it.at.isAfter(now) && it.key !in sent && it.commitment.start.toJavaInstant().isAfter(now) }.minOfOrNull { it.at }

  /** Today's and tomorrow's commitments, which are all an alert can be for. */
  fun upcoming(commitments: Commitments, today: LocalDate): List<Commitment> = commitments.on(today.toKotlinLocalDate()) + commitments.on(today.plusDays(1).toKotlinLocalDate())
}

/** The top bar's next commitment (gap #42, plan 5): "Next: CS 101, today 1:00 PM" over "ABC 100  ·  Leave by 12:45 PM". */
object NextCommitmentWords {
  fun title(c: Commitment, now: LocalDateTime, zone: ZoneId = ZoneId.systemDefault()): String {
    val start = c.start.local(zone)
    return "Next: ${c.title}, ${day(start.toLocalDate(), now.toLocalDate())} ${Formats.time(start.toLocalTime())}"
  }

  /** The place, and Leave by only with leave alerts on. Null when there's neither. */
  fun detail(c: Commitment, zone: ZoneId = ZoneId.systemDefault()): String? {
    val leave = if (LeaveAlerts.eligible(c) && c.leaveAlerts) c.leaveBy?.let { "Leave by ${Formats.time(it.local(zone).toLocalTime())}" } else null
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
