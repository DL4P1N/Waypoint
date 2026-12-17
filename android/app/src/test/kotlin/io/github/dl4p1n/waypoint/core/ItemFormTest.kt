package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The add and edit form, with the PC's words for what's missing. */
class ItemFormTest {
  private val today = LocalDate.of(2026, 11, 2)
  private val now = today.atTime(10, 0)

  private fun draft(kind: ItemKind = ItemKind.Task, title: String = "Made up errand", date: LocalDate? = null, time: LocalTime? = null) =
    ItemDraft(kind, title, date, time)

  @Test
  fun it_needs_a_title() {
    assertEquals("It needs a title.", ItemForm.problem(draft(title = "   "), now))
  }

  @Test
  fun only_a_task_may_have_no_date() {
    assertNull(ItemForm.problem(draft(ItemKind.Task), now))
    assertEquals("A deadline needs a date.", ItemForm.problem(draft(ItemKind.Deadline), now))
    assertEquals("A reminder needs a date.", ItemForm.problem(draft(ItemKind.Reminder), now))
    assertEquals("An event needs a date.", ItemForm.problem(draft(ItemKind.Event), now))
    assertEquals("An exam needs a date.", ItemForm.problem(draft(ItemKind.Exam), now))
  }

  @Test
  fun the_end_has_to_be_after_the_start() {
    val event = draft(ItemKind.Event, date = today.plusDays(1), time = LocalTime.of(18, 0))

    assertEquals("The end has to be after the start.", ItemForm.problem(event.copy(endTime = LocalTime.of(18, 0)), now))
    assertEquals("The end has to be after the start.", ItemForm.problem(event.copy(endTime = LocalTime.of(17, 0)), now))
    assertNull(ItemForm.problem(event.copy(endTime = LocalTime.of(19, 0)), now))
    assertEquals("An end time needs a start time.", ItemForm.problem(event.copy(time = null, endTime = LocalTime.of(19, 0)), now))
  }

  @Test
  fun only_an_event_has_an_end() {
    val task = draft(ItemKind.Task, date = today, time = LocalTime.of(18, 0)).copy(endTime = LocalTime.of(17, 0))

    assertNull(ItemForm.problem(task, now))
    assertNull(ItemForm.toItem(task, Item(0, ItemKind.Task, ""), today).endTime)
  }

  @Test
  fun a_reminder_needs_a_date_to_count_back_from() {
    assertEquals("A reminder needs a date to count back from.", ItemForm.problem(draft().copy(remindBeforeMinutes = 15), now))
  }

  @Test
  fun that_reminder_time_has_already_passed() {
    val soon = draft(date = today, time = LocalTime.of(10, 30))

    assertEquals("That reminder time has already passed.", ItemForm.problem(soon.copy(remindBeforeMinutes = 60), now))
    assertNull(ItemForm.problem(soon.copy(remindBeforeMinutes = 15), now))
    // Editing something else on an item whose reminder already went off doesn't trip over it.
    assertNull(ItemForm.problem(soon.copy(remindBeforeMinutes = 60), now, checkPassed = false))
  }

  @Test
  fun remind_choices_read_as_on_the_pc() {
    assertEquals(
      listOf("None", "When it's due", "15 minutes before", "1 hour before", "The day before"),
      ItemForm.remindChoices(ItemKind.Task).map { it.label },
    )
    assertEquals("When it's due", ItemForm.remindChoices(ItemKind.Deadline)[1].label)
    assertEquals("When it starts", ItemForm.remindChoices(ItemKind.Event)[1].label)
    assertEquals("When it starts", ItemForm.remindChoices(ItemKind.Reminder)[1].label)
    assertEquals(listOf(null, 0, 15, 60, 1440), ItemForm.remindChoices(ItemKind.Exam).map { it.minutesBefore })
  }

  @Test
  fun the_form_kinds_are_the_pcs() {
    assertEquals(listOf(ItemKind.Task, ItemKind.Deadline, ItemKind.Reminder, ItemKind.Event, ItemKind.Exam), ItemForm.kinds)
  }

  @Test
  fun a_draft_makes_an_item_with_its_repeat_and_keep_reminding() {
    val form =
      ItemDraft(ItemKind.Task, "Made up recycling", today, LocalTime.of(19, 0), repeatUnit = RecurrenceUnit.Week, repeatInterval = 2, remindBeforeMinutes = 60, keepReminding = true)

    val item = ItemForm.toItem(form, Item(0, ItemKind.Task, ""), today)

    assertEquals(Recurrence(RecurrenceUnit.Week, 2), item.recurrence)
    assertEquals(60, item.remindBeforeMinutes)
    assertEquals(30, item.repeatMinutes)
    assertEquals(ItemKind.Task, item.kind)
  }

  @Test
  fun a_monthly_repeat_keeps_its_day() {
    val item = ItemForm.toItem(ItemDraft(ItemKind.Reminder, "Made up rent", LocalDate.of(2026, 12, 31), repeatUnit = RecurrenceUnit.Month), Item(0, ItemKind.Task, ""), today)

    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 31), item.recurrence)
  }

  @Test
  fun fixing_a_typo_keeps_a_monthly_repeat_on_the_31st_after_a_short_month() {
    // Due on the 31st, it rolled over to Feb 28 and still means the 31st.
    val item = Item(7, ItemKind.Reminder, "Made up rnet", LocalDate.of(2027, 2, 28), recurrence = Recurrence(RecurrenceUnit.Month, 1, 31))

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(title = "Made up rent"), item, today)

    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 31), saved.recurrence)
    assertEquals(LocalDate.of(2027, 3, 31), saved.recurrence!!.next(saved.dueDate!!, saved.dueDate!!))
  }

  @Test
  fun fixing_a_typo_keeps_a_moved_monthly_repeat_on_its_usual_day() {
    // Usually the 1st, moved once to the 3rd.
    val item = Item(8, ItemKind.Reminder, "Made up rnet", LocalDate.of(2026, 12, 3), recurrence = Recurrence(RecurrenceUnit.Month, 1, 1), usualDate = LocalDate.of(2026, 12, 1))

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(title = "Made up rent"), item, today)

    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 1), saved.recurrence)
    assertEquals(LocalDate.of(2026, 12, 1), saved.usualDate)
  }

  @Test
  fun a_new_interval_on_the_same_date_keeps_the_usual_day() {
    val rolled = Item(9, ItemKind.Reminder, "Made up rent", LocalDate.of(2027, 2, 28), recurrence = Recurrence(RecurrenceUnit.Month, 1, 31))
    assertEquals(Recurrence(RecurrenceUnit.Month, 2, 31), ItemForm.toItem(ItemForm.draftOf(rolled).copy(repeatInterval = 2), rolled, today).recurrence)

    val moved = Item(10, ItemKind.Reminder, "Made up rent", LocalDate.of(2026, 12, 3), recurrence = Recurrence(RecurrenceUnit.Week, 1), usualDate = LocalDate.of(2026, 12, 1))
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 1), ItemForm.toItem(ItemForm.draftOf(moved).copy(repeatUnit = RecurrenceUnit.Month), moved, today).recurrence)
  }

  @Test
  fun a_new_date_is_the_repeats_new_day() {
    val item = Item(11, ItemKind.Reminder, "Made up rent", LocalDate.of(2026, 12, 3), recurrence = Recurrence(RecurrenceUnit.Month, 1, 1), usualDate = LocalDate.of(2026, 12, 1))

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(date = LocalDate.of(2026, 12, 15)), item, today)

    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 15), saved.recurrence)
    assertNull(saved.usualDate)
  }

  @Test
  fun a_repeat_with_no_date_starts_today() {
    val item = ItemForm.toItem(ItemDraft(ItemKind.Task, "Made up stretch", null, repeatUnit = RecurrenceUnit.Day), Item(0, ItemKind.Task, ""), today)

    assertEquals(today, item.dueDate)
    assertEquals(Recurrence(RecurrenceUnit.Day), item.recurrence)
  }

  @Test
  fun a_long_title_is_cut_and_kept_whole_and_the_form_shows_it_whole_again() {
    val long = "Ask the made up office about the parking permit. " + List(20) { "More detail here." }.joinToString(" ")

    val item = ItemForm.toItem(draft(title = long), Item(0, ItemKind.Task, ""), today)

    assertEquals("Ask the made up office about the parking permit.", item.title)
    assertEquals(long, item.body)
    assertEquals(long, ItemForm.draftOf(item).title)
  }

  @Test
  fun an_item_opens_as_it_was_saved() {
    val item =
      Item(4, ItemKind.Event, "Made up club night", today, LocalTime.of(18, 0), LocalTime.of(19, 30), recurrence = Recurrence(RecurrenceUnit.Week, 2), repeatMinutes = 30, remindBeforeMinutes = 15)

    val draft = ItemForm.draftOf(item)

    assertEquals(ItemDraft(ItemKind.Event, "Made up club night", today, LocalTime.of(18, 0), LocalTime.of(19, 30), RecurrenceUnit.Week, 2, 15, true), draft)
    assertEquals(item, ItemForm.toItem(draft, item, today))
  }

  @Test
  fun action_messages_read_as_on_the_pc() {
    assertEquals("Marked Made up errand done", Messages.markedDone("Made up errand"))
    assertEquals("Deleted Made up errand", Messages.deleted("Made up errand"))
    assertEquals("Made up errand is back on the list", Messages.reopened("Made up errand"))
    assertEquals("No more reminders for Made up errand", Messages.noMoreReminders("Made up errand"))
    assertEquals("Renamed to Made up errand", Messages.renamed("Made up errand"))
    assertEquals("Moved Made up errand to Fri, Nov 6", Messages.moved("Made up errand", today.plusDays(4), null))
    assertEquals("Moved Made up errand to Fri, Nov 6 3:30 PM", Messages.moved("Made up errand", today.plusDays(4), LocalTime.of(15, 30)))
    assertEquals("Done: Made up errand", Messages.doneReply(Item(1, ItemKind.Task, "Made up errand")))
    assertEquals(
      "Done for this time. It comes back on its next date.",
      Messages.doneReply(Item(1, ItemKind.Task, "Made up errand", recurrence = Recurrence(RecurrenceUnit.Day))),
    )
    assertEquals("Back in 15 minutes: Made up errand", Messages.backIn(15, "Made up errand"))
  }
}
