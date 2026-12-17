package io.github.dl4p1n.waypoint.core.cards

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.cards.CardButton.Done
import io.github.dl4p1n.waypoint.core.cards.CardButton.GotIt
import io.github.dl4p1n.waypoint.core.cards.CardButton.MoreTime
import io.github.dl4p1n.waypoint.core.cards.CardButton.NotNow
import io.github.dl4p1n.waypoint.core.cards.CardButton.Skip
import io.github.dl4p1n.waypoint.core.cards.CardButton.Start
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC's ReminderWindowTests and TransitionAssistTests, for the phone's cards. */
class CardRulesTest {
  private val today = LocalDate.of(2026, 11, 10)
  private val now = today.atTime(12, 0)

  private fun item(kind: ItemKind, title: String = "Made up essay", repeatMinutes: Int? = null, recurrence: Recurrence? = null) =
    Item(1, kind, title, today, LocalTime.of(12, 0), repeatMinutes = repeatMinutes, recurrence = recurrence)

  private fun plan(item: Item, followUp: Boolean = false, lastSpot: LocalDateTime? = null) =
    CardRules.plan(item, null, followUp, null, today, lastSpot, now)

  @Test
  fun a_task_offers_start_done_more_time_and_skip_in_the_pc_order() {
    val card = plan(item(ItemKind.Task))

    assertEquals(listOf(Start, Done, MoreTime, Skip), card.buttons)
    assertEquals(listOf("Start", "Done", "10 more minutes", "Skip"), card.buttons.map { it.label })
    assertEquals("Task", card.kind)
    assertTrue(card.offersSaveSpot)
  }

  @Test
  fun a_deadline_is_the_same_as_a_task() {
    assertEquals(listOf(Start, Done, MoreTime, Skip), plan(item(ItemKind.Deadline)).buttons)
  }

  @Test
  fun the_follow_up_offers_no_more_time_so_it_can_never_turn_into_a_chain() {
    assertEquals(listOf(Start, Done, Skip), plan(item(ItemKind.Task), followUp = true).buttons)
    assertEquals(listOf(Start, Skip), plan(item(ItemKind.Exam), followUp = true).buttons)
  }

  @Test
  fun an_exam_alert_offers_start_more_time_and_skip_without_done() {
    val card = plan(item(ItemKind.Exam, "Made up midterm"))

    assertEquals(listOf(Start, MoreTime, Skip), card.buttons)
    assertEquals("Exam", card.kind)
  }

  @Test
  fun a_plain_reminder_keeps_done_and_not_now() {
    val card = plan(item(ItemKind.Reminder, "Water the made up plants"))

    assertEquals(listOf(Done, NotNow), card.buttons)
    assertFalse(card.offersSaveSpot)
  }

  @Test
  fun the_card_not_now_brought_back_has_no_not_now_so_it_comes_back_once() {
    assertEquals(listOf(Done), plan(item(ItemKind.Reminder, "Water the made up plants"), followUp = true).buttons)
    assertEquals(listOf(GotIt), plan(item(ItemKind.Event, "Made up study group"), followUp = true).buttons)
    assertEquals(10, plan(item(ItemKind.Reminder)).snoozeMinutes)
    // One set to keep reminding keeps its own rhythm, every time.
    assertEquals(listOf(Start, Done, NotNow), plan(item(ItemKind.Task, repeatMinutes = 30), followUp = true).buttons)
  }

  @Test
  fun an_event_says_got_it_and_not_now() {
    assertEquals(listOf(GotIt, NotNow), plan(item(ItemKind.Event, "Made up study group")).buttons)
  }

  @Test
  fun one_that_keeps_reminding_keeps_its_own_rhythm_with_not_now_and_still_offers_start() {
    assertEquals(listOf(Start, Done, NotNow), plan(item(ItemKind.Task, repeatMinutes = 30)).buttons)
    // An exam that keeps reminding can be finished, so it says Done, as on the PC.
    assertEquals(listOf(Start, Done, NotNow), plan(item(ItemKind.Exam, repeatMinutes = 30)).buttons)
    assertEquals(30, plan(item(ItemKind.Task, repeatMinutes = 30)).snoozeMinutes)
  }

  @Test
  fun a_repeating_item_cant_be_started_and_keeps_done_or_got_it_with_not_now() {
    val weekly = Recurrence(RecurrenceUnit.Week)
    assertEquals(listOf(Done, NotNow), plan(item(ItemKind.Task, recurrence = weekly)).buttons)
    assertEquals(listOf(GotIt, NotNow), plan(item(ItemKind.Exam, recurrence = weekly)).buttons)
    assertEquals(listOf(GotIt, NotNow), plan(item(ItemKind.Event, recurrence = weekly)).buttons)
  }

  @Test
  fun a_notification_gets_the_first_three_buttons_and_the_card_gets_them_all() {
    val card = plan(item(ItemKind.Task))

    assertEquals(listOf(Start, Done, MoreTime), card.notificationButtons)
    assertEquals(listOf(Done, NotNow), plan(item(ItemKind.Reminder)).notificationButtons)
  }

  @Test
  fun save_my_spot_first_is_offered_only_when_none_was_saved_in_the_last_hour() {
    assertTrue(TransitionAssist.offersSaveSpot(null, now))
    assertFalse(TransitionAssist.offersSaveSpot(now.minusMinutes(20), now))
    assertTrue(TransitionAssist.offersSaveSpot(now.minusHours(2), now))
    assertFalse(plan(item(ItemKind.Task), lastSpot = now.minusMinutes(20)).offersSaveSpot)
    assertEquals("Save my spot first", TransitionAssist.SAVE_SPOT_LABEL)
  }

  @Test
  fun the_title_and_detail_follow_the_date_the_card_was_for() {
    val weekly = item(ItemKind.Reminder, "Take out the made up recycling", recurrence = Recurrence(RecurrenceUnit.Week)).copy(dueDate = today.plusDays(7))

    val card = CardRules.plan(weekly, null, false, today, today, null, now)

    assertEquals("Take out the made up recycling", card.title)
    assertEquals("Today 12:00 PM  ·  Every week", card.detail)
  }

  @Test
  fun a_card_with_its_own_message_names_the_item_in_the_detail() {
    val card = CardRules.plan(item(ItemKind.Exam, "Made up midterm"), "Pack a calculator", false, null, today, null, now)

    assertEquals("Pack a calculator", card.title)
    assertEquals("Made up midterm  ·  Today 12:00 PM", card.detail)
  }

  @Test
  fun a_card_swiped_away_comes_back_once_after_the_snooze_time() {
    val task = item(ItemKind.Task)

    assertTrue(CardRules.comesBack(task, cameBack = false))
    assertFalse(CardRules.comesBack(task, cameBack = true))
    assertEquals(now.plusMinutes(10), CardRules.comeBackAt(task, now))
    // One that keeps reminding comes back anyway, and one that's done has nothing to ask.
    assertFalse(CardRules.comesBack(item(ItemKind.Task, repeatMinutes = 30), cameBack = false))
    assertFalse(CardRules.comesBack(task.copy(done = true), cameBack = false))
  }

  @Test
  fun only_cards_with_start_can_mean_after_this() {
    assertTrue(CardRules.mayHold(item(ItemKind.Task)))
    assertTrue(CardRules.mayHold(item(ItemKind.Exam)))
    assertFalse(CardRules.mayHold(item(ItemKind.Reminder)))
    assertFalse(CardRules.mayHold(item(ItemKind.Event)))
    assertFalse(CardRules.mayHold(item(ItemKind.Task, recurrence = Recurrence(RecurrenceUnit.Day))))
  }

  @Test
  fun after_this_holds_after_half_an_hour_and_keeps_a_day() {
    assertFalse(AfterThis.due(now, now.plusMinutes(29)))
    assertTrue(AfterThis.due(now, now.plusMinutes(30)))
    assertEquals(now.plusMinutes(30), AfterThis.checkAt(now))
    assertFalse(AfterThis.tooOld(now.minusHours(23), now))
    assertTrue(AfterThis.tooOld(now.minusHours(25), now))
    assertEquals("Earlier you meant to: Write the made up essay", AfterThis.line("Write the made up essay"))
  }

  @Test
  fun replies_match_the_pc_and_discord() {
    assertEquals("Back once in 10 minutes: Made up essay", CardRules.moreTimeReply("Made up essay"))
    assertEquals("Okay. Made up essay is still on your list.", CardRules.skipReply("Made up essay"))
    assertEquals(now.plusMinutes(10), TransitionAssist.followUpAt(now))
  }
}
