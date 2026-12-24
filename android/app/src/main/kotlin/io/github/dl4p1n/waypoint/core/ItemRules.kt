package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.plan.ReminderPlan as EarlyReminders
import io.github.dl4p1n.waypoint.core.plan.RepeatRules
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import java.time.LocalDateTime
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinLocalTime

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
   * The next date comes from the shared RepeatRules, which the iPhone runs too.
   */
  fun finish(item: Item, now: LocalDateTime): FinishOutcome {
    val recurs = item.recurrence ?: return FinishOutcome.Closed(now)
    val next =
      RepeatRules.nextDate(
          recurs,
          item.dueDate?.toKotlinLocalDate(),
          item.usualDate?.toKotlinLocalDate(),
          item.dueTime?.toKotlinLocalTime(),
          now.toKotlinLocalDateTime(),
        )
        .toJavaLocalDate()
    val reminders = ReminderPlan.build(item.kind, next, item.dueTime, item.remindBeforeMinutes, null, now)
    return FinishOutcome.MovedOn(next, reminders)
  }

  /**
   * A card that came back after being swiped away has had its one return. A reminder that keeps reminding comes back after its repeat. A follow-up from Not now has said its piece. A
   * repeating item moves on to its next date, so it isn't stuck if nobody answers, but not for a reminder that came
   * ahead of its time. Anything else stays on the list
   * without popping up again.
   */
  fun afterFired(item: Item, reminder: StoredReminder, now: LocalDateTime): AfterFired {
    val minutes = ReminderPlan.repeatMinutes(item.repeatMinutes)
    return when {
      reminder.cameBack -> AfterFired.Dismiss
      minutes != null -> AfterFired.Again(now.plusMinutes(minutes.toLong()))
      reminder.followUp -> AfterFired.Dismiss
      // A dose stays on its day until Took it or Skip answers it, or the day is over (see Doses), as on the PC.
      Doses.isDose(item) -> AfterFired.Dismiss
      // "The day before" isn't the item's own time, so it stays on its day (TodoStore.moveOnMissed takes it from there).
      item.recurrence != null &&
        EarlyReminders.isAhead(reminder.at.toKotlinLocalDateTime(), item.dueDate?.toKotlinLocalDate(), item.dueTime?.toKotlinLocalTime(), now.toKotlinLocalDateTime()) ->
        AfterFired.Dismiss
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

  /**
   * Whether a reminder card's main button is Done: one that keeps reminding, or a Reminder, Task or Deadline. An
   * exam's or an event's says Got it instead. The PC's Activation.CardFinishes.
   */
  fun cardHasDone(item: Item): Boolean = io.github.dl4p1n.waypoint.core.cards.CardRules.cardFinishes(item)
}
