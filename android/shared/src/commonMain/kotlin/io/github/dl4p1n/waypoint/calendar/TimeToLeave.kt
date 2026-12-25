package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/** Which of a commitment's two Time to leave alerts. */
enum class LeaveStage {
  /** "{Title} coming up", 15 minutes before it's time to leave. */
  Warning,

  /** "Time to leave". */
  LeaveNow,
}

/** One Time to leave alert and when it's due. [key] is the same for the same alert every time it's worked out. */
data class LeaveMoment(val commitment: Commitment, val stage: LeaveStage, val at: Instant) {
  val key: String get() = "${commitment.ref}@${commitment.start}/${stage.name}"
}

/**
 * Time to leave, as the PC's ClassAlertTracker for any commitment with leave alerts on (docs/design/general-calendar-plan.md
 * 2.7): a heads-up 15 minutes before it's time to leave, then "Time to leave". A work shift never gets one: the user
 * works from home. Nothing is shown once the commitment has started. Pure; the clock and zone are passed in. Android
 * checks [due] when it wakes; a phone that sets its notifications ahead uses [stages] (LeavePhoneNotifications).
 */
object TimeToLeave {
  const val WARNING_MINUTES = 15
  const val LEAVE_TITLE = "Time to leave"

  fun warningTitle(c: Commitment) = "${c.title} coming up"

  /** "Leave by 12:45 PM", or null without leave alerts and a way to get there. */
  fun leaveBy(c: Commitment, zone: TimeZone): String? = c.leaveBy?.let { "Leave by ${TodoWords.time(it.toLocalDateTime(zone).time)}" }

  /** "Leave by 12:45 PM. ABC 100" */
  fun warningText(c: Commitment, zone: TimeZone): String {
    val leave = leaveBy(c, zone)?.let { "$it." }.orEmpty()
    return listOf(leave, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")
  }

  /** "CS 101, ABC 100" */
  fun leaveText(c: Commitment): String = listOf(c.title, c.place?.trim().orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")

  fun title(m: LeaveMoment): String = if (m.stage == LeaveStage.Warning) warningTitle(m.commitment) else LEAVE_TITLE

  fun text(m: LeaveMoment, zone: TimeZone): String = if (m.stage == LeaveStage.Warning) warningText(m.commitment, zone) else leaveText(m.commitment)

  /** Leave alerts on, minutes to get there, and not a work shift. A commitment of 0 minutes never gets one. */
  fun eligible(c: Commitment) = c.leaveBy != null && c.type != EventType.Shift

  /** Every stage of each eligible commitment, with when it's due. */
  fun stages(commitments: List<Commitment>): List<LeaveMoment> =
    commitments.filter(::eligible).flatMap { c ->
      val leave = c.leaveBy!!
      listOf(LeaveMoment(c, LeaveStage.Warning, leave - WARNING_MINUTES.minutes), LeaveMoment(c, LeaveStage.LeaveNow, leave))
    }

  /**
   * What to show now: for each commitment that hasn't started, its latest stage that's due and not yet [sent]. A
   * heads-up that was missed isn't shown once it's time to leave. [busy] holds back a heads-up while something else is
   * going on, as on the PC.
   */
  fun due(commitments: List<Commitment>, now: Instant, sent: Set<String>, busy: Boolean = false): List<LeaveMoment> =
    stages(commitments)
      .filter { it.commitment.start > now && it.at <= now }
      .groupBy { it.commitment.ref to it.commitment.start }
      .mapNotNull { (_, alerts) -> alerts.maxByOrNull { it.stage.ordinal } }
      .filter { it.key !in sent && !(busy && it.stage == LeaveStage.Warning) }
      .filterNot { alert -> alert.stage == LeaveStage.Warning && sent.contains(alert.key.replace("/Warning", "/LeaveNow")) }

  /** When the next alert after [now] is due, for the alarm. */
  fun nextAt(commitments: List<Commitment>, now: Instant, sent: Set<String>): Instant? =
    stages(commitments).filter { it.at > now && it.key !in sent && it.commitment.start > now }.minOfOrNull { it.at }

  /**
   * The calendar events among [commitments] that stand in for a regular schedule entry and get Time to leave through
   * it, by occurrence id. An appointment among them needs no reminder of its own before it starts (CalendarReminders).
   */
  fun scheduleLeaves(commitments: List<Commitment>): Set<Long> =
    commitments.filter { it.entryId != null && eligible(it) }.mapNotNull { it.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLongOrNull() }.toSet()

  /** Today's and tomorrow's commitments, which are all an alert can be for when the phone checks as it wakes. */
  fun upcoming(commitments: Commitments, today: LocalDate): List<Commitment> = ahead(commitments, today, 2)

  /** The commitments of [days] days from [today] on. */
  fun ahead(commitments: Commitments, today: LocalDate, days: Int): List<Commitment> = (0 until days).flatMap { commitments.on(today.plus(it, DateTimeUnit.DAY)) }
}
