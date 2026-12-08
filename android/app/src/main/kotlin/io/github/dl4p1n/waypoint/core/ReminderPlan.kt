package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Which reminders an item gets, ported from the PC's ReminderPlan. A Reminder gets one when it's due, and a missed
 * one still fires. An exam gets one the day before and one 45 minutes before. Anything else only gets the one
 * picked under "Remind me". Keep reminding me needs a first reminder, since repeats only follow one.
 */
object ReminderPlan {
  const val MIN_REPEAT_MINUTES = 5

  /** What "keep reminding me" sets: every half hour until it's done. */
  const val KEEP_REMINDING_MINUTES = 30

  /** How long Not now waits when the item doesn't keep reminding. */
  const val NOT_NOW_MINUTES = 15

  val DEFAULT_TIME: LocalTime = LocalTime.of(9, 0)

  private val examLeads = listOf(24L * 60, 45L)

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
        listOf(PlannedReminder(ItemGroups.dueMoment(date, time).minusMinutes(remindBeforeMinutes.toLong())))
          .filter { it.at.isAfter(now) }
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

  /** The same for a stored item. */
  fun build(item: Item, now: LocalDateTime): List<PlannedReminder> =
    build(item.kind, item.dueDate, item.dueTime, item.remindBeforeMinutes, item.repeatMinutes, now)

  fun repeatMinutes(minutes: Int?): Int? = minutes?.coerceAtLeast(MIN_REPEAT_MINUTES)

  /** How long Not now waits: the item's own repeat when it keeps reminding, or 15 minutes. */
  fun notNowMinutes(item: Item): Int = repeatMinutes(item.repeatMinutes) ?: NOT_NOW_MINUTES

  private fun fixed(kind: ItemKind, date: LocalDate?, time: LocalTime?, now: LocalDateTime): List<PlannedReminder> {
    if (date == null) return emptyList()
    val due = ItemGroups.dueMoment(date, time)
    return when (kind) {
      ItemKind.Reminder -> listOf(PlannedReminder(due))
      ItemKind.Exam -> examLeads.map { PlannedReminder(due.minusMinutes(it)) }.filter { it.at.isAfter(now) }
      else -> emptyList()
    }
  }
}
