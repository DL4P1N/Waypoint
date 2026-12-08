package io.github.dl4p1n.waypoint.core

import java.time.LocalDateTime

/** What finishing an item does to it. */
sealed interface FinishOutcome {
  /** It's done. */
  data class Closed(val doneAt: LocalDateTime) : FinishOutcome

  /** It repeats, so it stays open on its next date with fresh reminders. */
  data class MovedOn(val next: java.time.LocalDate, val reminders: List<PlannedReminder>) : FinishOutcome
}

/** What happens to a reminder once its notification has gone out. */
sealed interface AfterFired {
  /** It's had its say. */
  data object Dismiss : AfterFired

  /** Keep reminding me: it comes back after the item's repeat. */
  data class Again(val at: LocalDateTime) : AfterFired

  /** A repeating item that nobody answered moves on to its next date, logged as Past. */
  data class MoveOn(val outcome: FinishOutcome.MovedOn) : AfterFired
}

/** Done, and what a fired reminder leaves behind, ported from the PC's Finish and SettleSentReminder. */
object ItemRules {
  /**
   * Closes an item, or sends a repeating one on to its next date. Its next date counts from the usual date when it
   * was moved, and finishing yesterday's late doesn't use up today's if today's time hasn't come yet.
   */
  fun finish(item: Item, now: LocalDateTime): FinishOutcome {
    val recurs = item.recurrence ?: return FinishOutcome.Closed(now)
    val today = now.toLocalDate()
    val isOverdue = item.dueDate != null && item.dueDate.isBefore(today)
    val todayIsAhead = isOverdue && now.isBefore(ItemGroups.dueMoment(today, item.dueTime))
    val next = recurs.next(item.usualDate ?: item.dueDate ?: today, if (todayIsAhead) today.minusDays(1) else today)
    val reminders = ReminderPlan.build(item.kind, next, item.dueTime, item.remindBeforeMinutes, null, now)
    return FinishOutcome.MovedOn(next, reminders)
  }

  /**
   * A reminder that keeps reminding comes back after its repeat. A follow-up from Not now has said its piece. A
   * repeating item moves on to its next date, so it isn't stuck if nobody answers. Anything else stays on the list
   * without popping up again.
   */
  fun afterFired(item: Item, reminder: StoredReminder, now: LocalDateTime): AfterFired {
    val minutes = ReminderPlan.repeatMinutes(item.repeatMinutes)
    return when {
      minutes != null -> AfterFired.Again(now.plusMinutes(minutes.toLong()))
      reminder.followUp -> AfterFired.Dismiss
      item.recurrence != null -> AfterFired.MoveOn(finish(item, now) as FinishOutcome.MovedOn)
      else -> AfterFired.Dismiss
    }
  }

  /** Whether an item could have reminders to stop, so the menu only offers Stop reminders where it means something. */
  fun mayHaveReminders(item: Item): Boolean =
    !item.done &&
      (item.repeatMinutes != null ||
        item.remindBeforeMinutes != null ||
        (item.dueDate != null && (item.kind == ItemKind.Reminder || item.kind == ItemKind.Exam)))

  /** Whether a reminder card offers Done: a Reminder, Task or Deadline, or anything that repeats. An exam never does. */
  fun cardHasDone(item: Item): Boolean =
    item.kind != ItemKind.Exam && (item.kind in setOf(ItemKind.Reminder, ItemKind.Task, ItemKind.Deadline) || item.repeats)
}
