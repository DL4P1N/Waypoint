package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlanTest {
  private val now = LocalDate.of(2026, 11, 2).atTime(10, 0)
  private val today = now.toLocalDate()

  private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute)

  @Test
  fun a_reminder_gets_one_when_it_is_due() {
    val plan = ReminderPlan.build(ItemKind.Reminder, today, LocalTime.of(15, 0), null, null, now)

    assertEquals(listOf(PlannedReminder(at(today, 15))), plan)
  }

  @Test
  fun a_reminder_with_no_time_uses_nine_in_the_morning() {
    val plan = ReminderPlan.build(ItemKind.Reminder, today.plusDays(1), null, null, null, now)

    assertEquals(listOf(PlannedReminder(at(today.plusDays(1), 9))), plan)
  }

  @Test
  fun a_missed_reminder_still_fires() {
    val plan = ReminderPlan.build(ItemKind.Reminder, today, LocalTime.of(8, 0), null, null, now)

    assertEquals(listOf(PlannedReminder(at(today, 8))), plan)
  }

  @Test
  fun an_exam_gets_the_day_before_and_45_minutes_before() {
    val plan = ReminderPlan.build(ItemKind.Exam, today.plusDays(3), LocalTime.of(13, 0), null, null, now)

    assertEquals(listOf(PlannedReminder(at(today.plusDays(2), 13)), PlannedReminder(at(today.plusDays(3), 12, 15))), plan)
  }

  @Test
  fun an_exam_skips_leads_that_have_passed() {
    val plan = ReminderPlan.build(ItemKind.Exam, today, LocalTime.of(13, 0), null, null, now)

    assertEquals(listOf(PlannedReminder(at(today, 12, 15))), plan)
  }

  @Test
  fun tasks_deadlines_and_events_get_none_unless_chosen() {
    for (kind in listOf(ItemKind.Task, ItemKind.Deadline, ItemKind.Event)) {
      assertTrue(ReminderPlan.build(kind, today.plusDays(1), LocalTime.of(12, 0), null, null, now).isEmpty())
    }
  }

  @Test
  fun a_chosen_reminder_counts_back_from_the_due_moment() {
    val due = today.plusDays(1)

    assertEquals(listOf(PlannedReminder(at(due, 11, 45))), ReminderPlan.build(ItemKind.Task, due, LocalTime.of(12, 0), 15, null, now))
    assertEquals(listOf(PlannedReminder(at(due, 11))), ReminderPlan.build(ItemKind.Deadline, due, LocalTime.of(12, 0), 60, null, now))
    assertEquals(listOf(PlannedReminder(at(today, 12))), ReminderPlan.build(ItemKind.Event, due, LocalTime.of(12, 0), 24 * 60, null, now))
    // The day before nine o'clock tomorrow is nine today, which has already gone.
    assertTrue(ReminderPlan.build(ItemKind.Event, due, null, 24 * 60, null, now).isEmpty())
  }

  @Test
  fun a_reminder_with_a_chosen_lead_gets_both_and_no_doubles() {
    val due = today.plusDays(1)

    val both = ReminderPlan.build(ItemKind.Reminder, due, LocalTime.of(12, 0), 15, null, now)
    val same = ReminderPlan.build(ItemKind.Reminder, due, LocalTime.of(12, 0), 0, null, now)

    assertEquals(listOf(at(due, 11, 45), at(due, 12)), both.map { it.at })
    assertEquals(listOf(at(due, 12)), same.map { it.at })
  }

  @Test
  fun keep_reminding_needs_a_first_reminder_when_there_is_none() {
    val plan = ReminderPlan.build(ItemKind.Task, null, null, null, 30, now)

    assertEquals(listOf(PlannedReminder(now.plusMinutes(30))), plan)
  }

  @Test
  fun keep_reminding_is_never_more_often_than_five_minutes() {
    assertEquals(5, ReminderPlan.repeatMinutes(1))
    assertEquals(listOf(PlannedReminder(now.plusMinutes(5))), ReminderPlan.build(ItemKind.Task, null, null, null, 2, now))
  }

  @Test
  fun keep_reminding_adds_nothing_when_a_reminder_is_already_planned() {
    val plan = ReminderPlan.build(ItemKind.Reminder, today, LocalTime.of(15, 0), null, 30, now)

    assertEquals(listOf(PlannedReminder(at(today, 15))), plan)
  }

  @Test
  fun not_now_waits_fifteen_minutes_or_the_items_repeat() {
    assertEquals(15, ReminderPlan.notNowMinutes(Item(1, ItemKind.Reminder, "a")))
    assertEquals(30, ReminderPlan.notNowMinutes(Item(1, ItemKind.Reminder, "a", repeatMinutes = 30)))
  }

  @Test
  fun the_card_offers_done_on_what_can_be_finished_or_keeps_reminding_as_on_the_pc() {
    assertTrue(ItemRules.cardHasDone(Item(1, ItemKind.Reminder, "a")))
    assertTrue(ItemRules.cardHasDone(Item(1, ItemKind.Task, "a")))
    assertTrue(ItemRules.cardHasDone(Item(1, ItemKind.Deadline, "a")))
    assertFalse(ItemRules.cardHasDone(Item(1, ItemKind.Event, "a")))
    assertFalse(ItemRules.cardHasDone(Item(1, ItemKind.Event, "a", recurrence = Recurrence(RecurrenceUnit.Week))))
    assertFalse(ItemRules.cardHasDone(Item(1, ItemKind.Exam, "a")))
    assertTrue(ItemRules.cardHasDone(Item(1, ItemKind.Exam, "a", repeatMinutes = 30)))
  }

  @Test
  fun the_card_says_when_and_how_often() {
    val item = Item(1, ItemKind.Reminder, "Water the made up plants", today, LocalTime.of(15, 0), recurrence = Recurrence(RecurrenceUnit.Week))

    val card = ReminderCards.of(item, StoredReminder(9, 1, at(today, 15)), today)

    assertEquals("Water the made up plants", card.title)
    assertEquals("Today 3:00 PM  ·  Every week", card.detail)
    assertTrue(card.hasDone)
    assertEquals(15, card.notNowMinutes)
  }

  @Test
  fun a_card_with_its_own_message_names_the_item_first() {
    val item = Item(1, ItemKind.Exam, "Made up chemistry exam", today.plusDays(1), LocalTime.of(13, 0))

    val card = ReminderCards.of(item, StoredReminder(9, 1, at(today, 13), message = "Pack a calculator"), today)

    assertEquals("Pack a calculator", card.title)
    assertEquals("Made up chemistry exam  ·  Tomorrow 1:00 PM", card.detail)
    assertFalse(card.hasDone)
  }
}
