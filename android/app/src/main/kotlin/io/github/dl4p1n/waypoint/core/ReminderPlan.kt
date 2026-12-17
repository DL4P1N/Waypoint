package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.plan.ReminderPlan as SharedPlan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinLocalTime

/**
 * Which reminders an item gets, ported from the PC's ReminderPlan. A Reminder gets one when it's due, and a missed
 * one still fires. An exam gets one the day before and one 45 minutes before. Anything else only gets the one
 * picked under "Remind me". Keep reminding me needs a first reminder, since repeats only follow one. The rules are the
 * shared ones the iPhone runs too (ReminderPlan in the shared module); this maps them to java.time.
 */
object ReminderPlan {
  const val MIN_REPEAT_MINUTES = SharedPlan.MIN_REPEAT_MINUTES

  /** What "keep reminding me" sets: every half hour until it's done. */
  const val KEEP_REMINDING_MINUTES = SharedPlan.KEEP_REMINDING_MINUTES

  /** How long Not now waits when the item doesn't keep reminding: back once, ten minutes later. */
  const val NOT_NOW_MINUTES = SharedPlan.NOT_NOW_MINUTES

  val DEFAULT_TIME: LocalTime = LocalTime.of(SharedPlan.DEFAULT_TIME.hour, SharedPlan.DEFAULT_TIME.minute)

  fun build(
    kind: ItemKind,
    date: LocalDate?,
    time: LocalTime?,
    remindBeforeMinutes: Int?,
    repeatMinutes: Int?,
    now: LocalDateTime,
  ): List<PlannedReminder> =
    SharedPlan.build(kind, date?.toKotlinLocalDate(), time?.toKotlinLocalTime(), remindBeforeMinutes, repeatMinutes, now.toKotlinLocalDateTime()).map {
      PlannedReminder(it.at.toJavaLocalDateTime(), it.message)
    }

  /** The same for a stored item. */
  fun build(item: Item, now: LocalDateTime): List<PlannedReminder> =
    build(item.kind, item.dueDate, item.dueTime, item.remindBeforeMinutes, item.repeatMinutes, now)

  fun repeatMinutes(minutes: Int?): Int? = SharedPlan.repeatMinutes(minutes)

  /** How long Not now waits: the item's own repeat when it keeps reminding, or 10 minutes, once. */
  fun notNowMinutes(item: Item): Int = SharedPlan.notNowMinutes(item.repeatMinutes)

  /** Whether a card offers Not now: not the follow-up of a plain reminder, so it comes back only once. */
  fun offersNotNow(item: Item, followUp: Boolean): Boolean = SharedPlan.offersNotNow(item.repeatMinutes, followUp)
}
