package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Done on repeating items, and what a reminder leaves behind once it has gone off. */
class ItemRulesTest {
  private val today = LocalDate.of(2026, 11, 2)
  private val now = today.atTime(10, 0)

  private fun stretch(date: LocalDate?, time: LocalTime? = null, recurrence: Recurrence? = Recurrence(RecurrenceUnit.Day)) =
    Item(7, ItemKind.Reminder, "Made up stretch", date, time, recurrence = recurrence)

  @Test
  fun a_plain_item_is_closed_when_done() {
    assertEquals(FinishOutcome.Closed(now), ItemRules.finish(Item(1, ItemKind.Task, "a", today), now))
  }

  @Test
  fun a_repeating_item_moves_to_its_next_date_with_a_fresh_reminder() {
    val outcome = ItemRules.finish(stretch(today, LocalTime.of(15, 0)), now) as FinishOutcome.MovedOn

    assertEquals(today.plusDays(1), outcome.next)
    assertEquals(listOf(PlannedReminder(today.plusDays(1).atTime(15, 0))), outcome.reminders)
  }

  @Test
  fun a_weekly_one_moves_a_week() {
    val outcome = ItemRules.finish(stretch(today, recurrence = Recurrence(RecurrenceUnit.Week)), now) as FinishOutcome.MovedOn

    assertEquals(today.plusDays(7), outcome.next)
  }

  @Test
  fun a_monthly_one_keeps_its_day() {
    val jan31 = LocalDate.of(2027, 1, 31)
    val item = stretch(jan31, recurrence = Recurrence(RecurrenceUnit.Month, 1, 31))

    val outcome = ItemRules.finish(item, jan31.atTime(10, 0)) as FinishOutcome.MovedOn

    assertEquals(LocalDate.of(2027, 2, 28), outcome.next)
  }

  @Test
  fun finishing_a_late_one_skips_past_the_missed_days() {
    val outcome = ItemRules.finish(stretch(today.minusDays(3), LocalTime.of(8, 0)), now) as FinishOutcome.MovedOn

    // Today's 8:00 has already gone, so the next one is tomorrow.
    assertEquals(today.plusDays(1), outcome.next)
  }

  @Test
  fun finishing_yesterdays_late_keeps_todays_if_its_time_is_still_ahead() {
    val outcome = ItemRules.finish(stretch(today.minusDays(1), LocalTime.of(18, 0)), now) as FinishOutcome.MovedOn

    assertEquals(today, outcome.next)
    assertEquals(listOf(PlannedReminder(today.atTime(18, 0))), outcome.reminders)
  }

  @Test
  fun a_moved_occurrence_counts_on_from_its_usual_date() {
    // Every week on Mondays, moved this once to Wednesday: the next one is still the Monday after.
    val monday = today
    val moved = stretch(monday.plusDays(2), recurrence = Recurrence(RecurrenceUnit.Week)).copy(usualDate = monday)

    val outcome = ItemRules.finish(moved, monday.plusDays(2).atTime(10, 0)) as FinishOutcome.MovedOn

    assertEquals(monday.plusDays(7), outcome.next)
  }

  @Test
  fun a_repeating_item_with_no_date_starts_counting_from_today() {
    val outcome = ItemRules.finish(stretch(null), now) as FinishOutcome.MovedOn

    assertEquals(today.plusDays(1), outcome.next)
  }

  @Test
  fun a_repeating_task_gets_its_chosen_reminder_again() {
    val task = Item(3, ItemKind.Task, "Made up recycling", today, LocalTime.of(19, 0), recurrence = Recurrence(RecurrenceUnit.Week), remindBeforeMinutes = 60)

    val outcome = ItemRules.finish(task, now) as FinishOutcome.MovedOn

    assertEquals(listOf(PlannedReminder(today.plusDays(7).atTime(18, 0))), outcome.reminders)
  }

  @Test
  fun keep_reminding_brings_it_back_after_its_repeat() {
    val item = Item(1, ItemKind.Task, "a", repeatMinutes = 30)

    val after = ItemRules.afterFired(item, StoredReminder(1, 1, now), now)

    assertEquals(AfterFired.Again(now.plusMinutes(30)), after)
  }

  @Test
  fun a_plain_reminder_is_dismissed_once_sent() {
    val after = ItemRules.afterFired(Item(1, ItemKind.Reminder, "a", today), StoredReminder(1, 1, now), now)

    assertEquals(AfterFired.Dismiss, after)
  }

  @Test
  fun a_repeating_one_nobody_answered_moves_on() {
    val after = ItemRules.afterFired(stretch(today, LocalTime.of(10, 0)), StoredReminder(1, 7, now), now)

    assertTrue(after is AfterFired.MoveOn)
    assertEquals(today.plusDays(1), (after as AfterFired.MoveOn).outcome.next)
  }

  @Test
  fun a_repeating_one_reminded_early_stays_on_its_day() {
    val meeting = Item(7, ItemKind.Event, "Team meeting", today.plusDays(1), LocalTime.of(10, 0), recurrence = Recurrence(RecurrenceUnit.Week), remindBeforeMinutes = 1440)
    assertEquals(AfterFired.Dismiss, ItemRules.afterFired(meeting, StoredReminder(1, 7, now), now))

    // 15 minutes before: the reminder at its own time still has to ring.
    val soon = stretch(today, LocalTime.of(10, 15)).copy(remindBeforeMinutes = 15)
    assertEquals(AfterFired.Dismiss, ItemRules.afterFired(soon, StoredReminder(1, 7, now), now))
    assertTrue(ItemRules.afterFired(soon, StoredReminder(2, 7, today.atTime(10, 15)), today.atTime(10, 15)) is AfterFired.MoveOn)
  }

  @Test
  fun an_early_reminder_that_only_goes_out_after_the_day_moves_the_item_on() {
    val meeting = Item(7, ItemKind.Event, "Team meeting", today.minusDays(1), LocalTime.of(10, 0), recurrence = Recurrence(RecurrenceUnit.Week), remindBeforeMinutes = 60)

    val after = ItemRules.afterFired(meeting, StoredReminder(1, 7, today.minusDays(1).atTime(9, 0)), now)

    assertEquals(today.plusDays(6), (after as AfterFired.MoveOn).outcome.next)
  }

  @Test
  fun a_not_now_follow_up_never_moves_the_item_on() {
    val after = ItemRules.afterFired(stretch(today), StoredReminder(1, 7, now, followUp = true), now)

    assertEquals(AfterFired.Dismiss, after)
  }
}
