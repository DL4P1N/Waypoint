package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardRules
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Doses, Waiting on and This didn't help, the PC's rules and words. All the data is made up. */
class DosesTest {
  private val today = LocalDate.of(2026, 12, 9)
  private val now = today.atTime(15, 0)
  private val dose = Item(1, ItemKind.Reminder, "Made up vitamin", today, LocalTime.of(8, 0), recurrence = Recurrence(RecurrenceUnit.Day), dose = true)

  @Test
  fun answers_say_only_what_was_marked() {
    val record = DoseRecord(dose, listOf(DoseTaken(today, today.atTime(8, 12))))
    assertEquals("Yes, at 8:12 AM today.", Doses.answer(record, false, now))
    assertEquals("Not marked today. Nothing marked in the last 30 days.", Doses.answer(DoseRecord(dose, emptyList()), false, now))
    assertEquals("Already marked taken at 8:12 AM.", Doses.alreadyTaken(today.atTime(8, 12), now))
    assertEquals("Already marked taken yesterday at 8:12 AM.", Doses.alreadyTaken(today.minusDays(1).atTime(8, 12), now))
    assertEquals("Made up vitamin: marked taken at 3:00 PM.", Doses.marked("Made up vitamin", now))
  }

  @Test
  fun only_a_repeating_top_item_can_be_a_dose() {
    assertTrue(Doses.canMark(dose.copy(dose = false)))
    assertFalse(Doses.canMark(dose.copy(recurrence = null)))
    assertFalse(Doses.canMark(dose.copy(parentItemId = 4)))
    assertTrue(Doses.isDose(dose))
    assertFalse(Doses.isDose(dose.copy(recurrence = null)))
    assertEquals("Made up vitamin is now a dose. Its reminder says Took it.", Doses.nowADose("Made up vitamin"))
    assertEquals("Made up vitamin is a plain reminder again.", Doses.plainAgain("Made up vitamin"))
  }

  @Test
  fun a_dose_stays_on_its_day_when_its_reminder_goes_out() {
    val reminder = StoredReminder(1, 1, today.atTime(8, 0))
    assertEquals(AfterFired.Dismiss, ItemRules.afterFired(dose, reminder, today.atTime(8, 0)))
    assertTrue(ItemRules.afterFired(dose.copy(dose = false), reminder, today.atTime(8, 0)) is AfterFired.MoveOn)
  }

  @Test
  fun a_dose_whose_day_ended_moves_on_to_today_even_after_todays_time() {
    val yesterdays = dose.copy(dueDate = today.minusDays(1))
    val kept = ItemRules.finish(yesterdays, today.atTime(9, 30), keepToday = true) as FinishOutcome.MovedOn
    assertEquals(today, kept.next)
    val plain = ItemRules.finish(yesterdays, today.atTime(9, 30)) as FinishOutcome.MovedOn
    assertEquals(today.plusDays(1), plain.next)
  }

  @Test
  fun a_doses_card_offers_took_it_not_now_once_and_skip() {
    val first = CardRules.plan(dose, null, followUp = false, dueOn = today, today = today, lastSpotSaved = null, now = now)
    assertEquals(listOf(CardButton.TookIt, CardButton.NotNow, CardButton.Skip), first.buttons)
    assertEquals(listOf("Took it", "Not now", "Skip"), first.buttons.map { it.label })
    assertFalse(first.offersSaveSpot)
    val back = CardRules.plan(dose, null, followUp = true, dueOn = today, today = today, lastSpotSaved = null, now = now)
    assertEquals(listOf(CardButton.TookIt, CardButton.Skip), back.buttons)
  }

  @Test
  fun the_row_menu_says_took_it_and_offers_not_a_dose() {
    val words = RowActions.forItem(dose).map { RowActions.label(it, dose = true) }
    assertEquals("Took it", words.first())
    assertTrue("Not a dose" in words)
    assertTrue("Mark as a dose" in RowActions.forItem(dose.copy(dose = false)).map { RowActions.label(it) })
    assertFalse(RowAction.Dose in RowActions.forItem(dose.copy(recurrence = null)))
  }
}

class WaitingOnTest {
  private val today = LocalDate.of(2026, 12, 9)
  private val wait =
    Waiting(7, "Ask about the made up extension", "Prof. Ash", "the made up extension", LocalDateTime.of(2026, 12, 7, 10, 5), LocalDate.of(2026, 12, 11), "ash@example.edu")

  @Test
  fun the_usual_check_back_is_a_few_days_and_never_a_weekend() {
    assertEquals(LocalDate.of(2026, 12, 14), WaitingOn.defaultFollowUp(LocalDate.of(2026, 12, 10)))
    assertEquals(LocalDate.of(2026, 12, 14), WaitingOn.defaultFollowUp(LocalDate.of(2026, 12, 11)))
    // Wednesday's few days land on Saturday, so it's Monday.
    assertEquals(LocalDate.of(2026, 12, 14), WaitingOn.defaultFollowUp(today))
    assertEquals(WaitingOn.defaultFollowUp(today), WaitingOn.followUpOr(today, today))
    assertEquals(today.plusDays(7), WaitingOn.followUpOr(today.plusDays(7), today))
  }

  @Test
  fun the_draft_is_polite_and_only_text() {
    assertEquals(
      "Hi Prof. Ash,\n\nI wanted to follow up on my message from Monday, December 7 about the made up extension. When you have a moment, could you let me know where things stand?\n\nThank you,",
      WaitingOn.draft(wait),
    )
    assertEquals("Hello,", WaitingOn.greeting("HR"))
    assertEquals("Hello,", WaitingOn.greeting("my professor"))
    assertEquals("Following up: the made up extension", WaitingOn.subject(wait))
    assertEquals("Copied a follow-up for Prof. Ash. Nothing was sent.", WaitingOn.copied("Prof. Ash"))
  }

  @Test
  fun the_nudge_and_row_say_the_pcs_words() {
    assertEquals(
      "Follow up with Prof. Ash? Say \"still waiting\" to check again in a few days, or \"draft follow up\" for a short note.",
      WaitingOn.nudgeMessage(wait),
    )
    assertEquals("Waiting on Prof. Ash until Fri, Dec 11", WaitingOn.detail(wait))
    assertEquals("Prof. Ash wrote back", WaitingOn.detail(wait.copy(repliedAt = LocalDateTime.of(2026, 12, 9, 9, 0))))
    assertEquals("Still waiting on Prof. Ash. I'll check in Friday.", WaitingOn.stillWaiting("Prof. Ash", LocalDate.of(2026, 12, 11), today))
    assertEquals("Waiting on  ·  2", WaitingOn.filterLabel(2))
    assertEquals("Waiting on", WaitingOn.filterLabel(0))
  }

  @Test
  fun a_wait_is_quiet_until_its_day() {
    assertFalse(wait.isDue(today))
    assertTrue(wait.isDue(LocalDate.of(2026, 12, 11)))
    assertTrue(wait.copy(repliedAt = LocalDateTime.of(2026, 12, 9, 9, 0)).isDue(today))
  }

  @Test
  fun short_replies_and_the_form_read_as_on_the_pc() {
    assertEquals(WaitingWord.StillWaiting, WaitingOn.parseWord("Still waiting"))
    assertEquals(WaitingWord.Draft, WaitingOn.parseWord("draft follow-up"))
    assertNull(WaitingOn.parseWord("still waiting for the bus"))
    assertEquals("Say who you're waiting on.", WaitingOn.problem(" ", null))
    assertEquals("That email doesn't look right. Leave it empty if you're not sure.", WaitingOn.problem("Prof. Ash", "ash"))
    assertNull(WaitingOn.problem("Prof. Ash", ""))
    assertEquals("In a few days, Mon, Dec 14", WaitingOn.choices(today).first().first)
  }

  @Test
  fun a_nudges_card_offers_follow_up_still_waiting_and_done() {
    val item = Item(7, ItemKind.Task, wait.title)
    val plan = CardRules.plan(item, WaitingOn.nudgeMessage(wait), false, null, today, null, today.atTime(10, 0), waiting = true)
    assertEquals(listOf("Follow up", "Still waiting", "Done"), plan.buttons.map { it.label })
    assertFalse(CardRules.mayHold(item, waiting = true))
  }

  @Test
  fun the_menu_offers_waiting_on_someone_or_a_waits_own_lines() {
    val task = Item(7, ItemKind.Task, wait.title)
    val words = RowActions.forItem(task, feedback = true).map { RowActions.label(it) }
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Waiting on someone...", "Copy title", "This didn't help...", "Delete"), words)
    val waiting = RowActions.forItem(task, waiting = true, feedback = true)
    assertEquals(
      listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy follow-up draft", "Still waiting", "Not waiting anymore", "Copy title", "This didn't help...", "Delete"),
      waiting.map { RowActions.label(it) },
    )
    assertEquals(
      listOf(RowActionGroup.Do, RowActionGroup.Change, RowActionGroup.FollowUp, RowActionGroup.Copy, RowActionGroup.Feedback, RowActionGroup.Remove),
      waiting.map(RowActions::groupOf).distinct(),
    )
    assertTrue(RowActions.hasSubmenu(RowAction.StillWaiting))
    assertFalse(RowAction.WaitOn in RowActions.forItem(Item(8, ItemKind.Reminder, "Made up call")))
  }
}

class FeedbackTest {
  @Test
  fun a_note_is_one_short_line() {
    assertNull(Feedback.cleanNote("  \n "))
    assertEquals("too early in the day", Feedback.cleanNote("too early\nin the day"))
    assertEquals(200, Feedback.cleanNote("x".repeat(300))!!.length)
  }

  @Test
  fun an_entry_reads_as_on_the_pcs_settings() {
    val at = LocalDateTime.of(2026, 11, 11, 15, 5)
    assertEquals("Nov 11, 3:05 PM  ·  Reminder card  ·  Call the made up bank: too early", Feedback.describe(FeedbackEntry(1, at, Feedback.REMINDER, "Call the made up bank", "too early")))
    assertEquals("Nov 11, 3:05 PM  ·  To do row menu", Feedback.describe(FeedbackEntry(2, at, Feedback.ROW, null, null)))
    assertEquals("Cleared 1 entry.", Feedback.cleared(1))
    assertEquals("Cleared 3 entries.", Feedback.cleared(3))
    assertEquals("Noted for Made up call. Anything to add? You can leave this blank.", Feedback.askFor("Made up call"))
  }
}
