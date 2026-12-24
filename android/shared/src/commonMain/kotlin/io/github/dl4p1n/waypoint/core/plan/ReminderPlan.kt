package io.github.dl4p1n.waypoint.core.plan

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** A reminder to be made: when it fires, and what it says, or null to say the item's title. */
data class PlannedReminder(val at: LocalDateTime, val message: String? = null)

/**
 * Which reminders an item gets, ported from the PC's ReminderPlan, shared by both phones (the Android app's
 * ReminderPlan maps it to java.time). A Reminder gets one when it's due, and a missed one still fires. An exam gets
 * one the day before and one 45 minutes before. Anything else only gets the one picked under "Remind me". Keep
 * reminding me needs a first reminder, since repeats only follow one.
 */
object ReminderPlan {
  const val MIN_REPEAT_MINUTES = 5

  /** What "keep reminding me" sets: every half hour until it's done. */
  const val KEEP_REMINDING_MINUTES = 30

  /** The time an item with a date and no time counts as due. */
  val DEFAULT_TIME: LocalTime = LocalTime(9, 0)

  private val examLeads = listOf(24L * 60, 45L)

  /** When an item on [date] at [time] is due: its time, or 9 in the morning when it has none. */
  fun dueMoment(date: LocalDate, time: LocalTime?): LocalDateTime = LocalDateTime(date, time ?: DEFAULT_TIME)

  /**
   * Whether a repeating item whose reminder went off at [at] waits for its own time: the reminder was an early one
   * ("the day before") and the item's day isn't over. The PC's ReminderPlan.IsAhead.
   */
  fun isAhead(at: LocalDateTime, date: LocalDate?, time: LocalTime?, now: LocalDateTime): Boolean =
    date != null && at.isBefore(dueMoment(date, time)) && !date.isBefore(now.date)

  fun build(
    kind: ItemKind,
    date: LocalDate?,
    time: LocalTime?,
    remindBeforeMinutes: Int?,
    repeatMinutes: Int?,
    now: LocalDateTime,
  ): List<PlannedReminder> {
    val fixed = fixed(kind, date, time, now)
    val chosen =
      if (date != null && remindBeforeMinutes != null) {
        listOf(PlannedReminder(dueMoment(date, time).minusMinutes(remindBeforeMinutes.toLong()))).filter { it.at.isAfter(now) }
      } else {
        emptyList()
      }

    val reminders = (fixed + chosen).distinctBy { it.at }.sortedBy { it.at }.toMutableList()
    val minutes = repeatMinutes(repeatMinutes)
    if (reminders.isEmpty() && minutes != null) {
      reminders += PlannedReminder(now.plusMinutes(minutes.toLong()))
    }
    return reminders
  }

  fun repeatMinutes(minutes: Int?): Int? = minutes?.coerceAtLeast(MIN_REPEAT_MINUTES)

  /** Not now on a plain reminder brings it back once, ten minutes later (the PC's TransitionAssist.NotNowMinutes). */
  const val NOT_NOW_MINUTES = 10

  /** How long Not now waits: the item's own repeat when it keeps reminding, or [NOT_NOW_MINUTES]. */
  fun notNowMinutes(repeatMinutes: Int?): Int = repeatMinutes(repeatMinutes) ?: NOT_NOW_MINUTES

  /** Whether Not now marks the reminder it brings back as the follow-up: only on one that doesn't keep reminding. */
  fun notNowFollowsUp(repeatMinutes: Int?): Boolean = repeatMinutes == null

  /**
   * Whether a card offers Not now. The one Not now brought back doesn't, so it never turns into a chain; one set to
   * keep reminding always does, since coming back is what it's for (the PC's TransitionAssist.OffersNotNow).
   */
  fun offersNotNow(repeatMinutes: Int?, followUp: Boolean): Boolean = repeatMinutes != null || !followUp

  private fun fixed(kind: ItemKind, date: LocalDate?, time: LocalTime?, now: LocalDateTime): List<PlannedReminder> {
    if (date == null) return emptyList()
    val due = dueMoment(date, time)
    return when (kind) {
      ItemKind.Reminder -> listOf(PlannedReminder(due))
      ItemKind.Exam -> examLeads.map { PlannedReminder(due.minusMinutes(it)) }.filter { it.at.isAfter(now) }
      else -> emptyList()
    }
  }
}

/** Done on a repeating item, ported from the PC's Finish, shared by both phones (the Android app's ItemRules.finish). */
object RepeatRules {
  /**
   * The date a repeating item moves on to when it's done. It counts from the usual date when the item was moved, and
   * finishing yesterday's late doesn't use up today's if today's time hasn't come yet. [keepToday] moves an earlier
   * day's on to today's, if today has one, even once today's time has passed (a dose whose day ended).
   */
  fun nextDate(
    recurrence: Recurrence,
    dueDate: LocalDate?,
    usualDate: LocalDate?,
    dueTime: LocalTime?,
    now: LocalDateTime,
    keepToday: Boolean = false,
  ): LocalDate {
    val today = now.date
    val isOverdue = dueDate != null && dueDate.isBefore(today)
    val todayIsAhead = isOverdue && now.isBefore(ReminderPlan.dueMoment(today, dueTime))
    return recurrence.next(usualDate ?: dueDate ?: today, if (todayIsAhead || (keepToday && isOverdue)) today.minusDays(1) else today)
  }
}
