package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.Formats
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

enum class LeaveStage {
  /** "{Title} coming up", 15 minutes before it's time to leave. */
  Warning,

  /** "Time to leave". */
  LeaveNow,
}

/** One Time to leave alert to show. [key] is the same for the same alert on every check, so it's shown once. */
data class LeaveAlert(val commitment: Commitment, val stage: LeaveStage, val at: Instant) {
  val key: String get() = "${commitment.ref}@${commitment.start.toInstant()}/${stage.name}"

  val title: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningTitle(commitment) else LeaveAlerts.LEAVE_TITLE

  val text: String get() = if (stage == LeaveStage.Warning) LeaveAlerts.warningText(commitment) else LeaveAlerts.leaveText(commitment)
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
  fun warningText(c: Commitment): String {
    val leave = c.leaveBy?.let { "Leave by ${Formats.time(it.toLocalTime())}." } ?: ""
    return listOf(leave, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
  }

  /** "CS 101, ABC 100" */
  fun leaveText(c: Commitment): String = listOf(c.title, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")

  fun eligible(c: Commitment) = c.leaveBy != null && c.type != EventType.Shift

  /** Every stage of each eligible commitment, with when it's due. */
  fun stages(commitments: List<Commitment>): List<LeaveAlert> =
    commitments.filter(::eligible).flatMap { c ->
      val leave = c.leaveBy!!.toInstant()
      listOf(LeaveAlert(c, LeaveStage.Warning, leave.minus(WARNING_MINUTES, ChronoUnit.MINUTES)), LeaveAlert(c, LeaveStage.LeaveNow, leave))
    }

  /**
   * What to show now: for each commitment that hasn't started, its latest stage that's due and not yet [sent]. A
   * heads-up that was missed isn't shown once it's time to leave. [busy] holds back a heads-up while something else is
   * going on, as on the PC.
   */
  fun due(commitments: List<Commitment>, now: Instant, sent: Set<String>, busy: Boolean = false): List<LeaveAlert> =
    stages(commitments)
      .filter { it.commitment.start.toInstant().isAfter(now) && !it.at.isAfter(now) }
      .groupBy { it.commitment.ref to it.commitment.start }
      .mapNotNull { (_, alerts) -> alerts.maxByOrNull { it.stage.ordinal } }
      .filter { it.key !in sent && !(busy && it.stage == LeaveStage.Warning) }
      .filterNot { alert -> alert.stage == LeaveStage.Warning && sent.contains(alert.key.replace("/Warning", "/LeaveNow")) }

  /** When the next alert after [now] is due, for the alarm. */
  fun nextAt(commitments: List<Commitment>, now: Instant, sent: Set<String>): Instant? =
    stages(commitments).filter { it.at.isAfter(now) && it.key !in sent && it.commitment.start.toInstant().isAfter(now) }.minOfOrNull { it.at }

  /** Today's and tomorrow's commitments, which are all an alert can be for. */
  fun upcoming(commitments: Commitments, today: LocalDate): List<Commitment> = commitments.on(today) + commitments.on(today.plusDays(1))
}

/** The top bar's next commitment (gap #42, plan 5): "Next: CS 101, today 1:00 PM" over "ABC 100  ·  Leave by 12:45 PM". */
object NextCommitmentWords {
  fun title(c: Commitment, now: LocalDateTime): String {
    val start = c.start.toLocalDateTime()
    return "Next: ${c.title}, ${day(start.toLocalDate(), now.toLocalDate())} ${Formats.time(start.toLocalTime())}"
  }

  /** The place, and Leave by only with leave alerts on. Null when there's neither. */
  fun detail(c: Commitment): String? {
    val leave = if (LeaveAlerts.eligible(c) && c.leaveAlerts) c.leaveBy?.let { "Leave by ${Formats.time(it.toLocalTime())}" } else null
    return listOfNotNull(c.place?.trim()?.takeIf { it.isNotEmpty() }, leave).joinToString("  ·  ").ifEmpty { null }
  }

  /** To do's figure for it: the start time ("2:00 PM") as the number. */
  fun figureTime(c: Commitment): String = Formats.time(c.start.toLocalDateTime().toLocalTime())

  /** The figure's label: "next: CS 101", the day when it isn't today, and Leave by only with leave alerts on. */
  fun figureLabel(c: Commitment, now: LocalDateTime): String {
    val date = c.start.toLocalDateTime().toLocalDate()
    val day = if (date.isAfter(now.toLocalDate())) ", ${day(date, now.toLocalDate())}" else ""
    val leave = if (LeaveAlerts.eligible(c) && c.leaveAlerts) c.leaveBy?.let { "  ·  leave by ${Formats.time(it.toLocalTime())}" } ?: "" else ""
    return "next: ${c.title}$day$leave"
  }

  /** "today", "tomorrow", a weekday for 2 to 6 days ahead, then "Mon, Dec 14". */
  fun day(date: LocalDate, today: LocalDate): String {
    val days = ChronoUnit.DAYS.between(today, date)
    return when {
      days <= 0L -> "today"
      days == 1L -> "tomorrow"
      days < 7 -> Formats.weekday(date)
      else -> Formats.day(date)
    }
  }
}
