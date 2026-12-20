package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueOn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** The add and edit form, with the PC's words for what's missing. */
class ItemFormTest {
  private val today = LocalDate(2026, 11, 2)
  private val now = LocalDateTime(today, LocalTime(10, 0))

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
    val event = draft(ItemKind.Event, date = today.plusDays(1), time = LocalTime(18, 0))

    assertEquals("The end has to be after the start.", ItemForm.problem(event.copy(endTime = LocalTime(18, 0)), now))
    assertEquals("The end has to be after the start.", ItemForm.problem(event.copy(endTime = LocalTime(17, 0)), now))
    assertNull(ItemForm.problem(event.copy(endTime = LocalTime(19, 0)), now))
    assertEquals("An end time needs a start time.", ItemForm.problem(event.copy(time = null, endTime = LocalTime(19, 0)), now))
  }

  @Test
  fun only_an_event_has_an_end() {
    val task = draft(ItemKind.Task, date = today, time = LocalTime(18, 0)).copy(endTime = LocalTime(17, 0))

    assertNull(ItemForm.problem(task, now))
    assertNull(ItemForm.toItem(task, ItemForm.blank(), today).endTime)
  }

  @Test
  fun a_reminder_needs_a_date_to_count_back_from() {
    assertEquals("A reminder needs a date to count back from.", ItemForm.problem(draft().copy(remindBeforeMinutes = 15), now))
  }

  @Test
  fun that_reminder_time_has_already_passed() {
    val soon = draft(date = today, time = LocalTime(10, 30))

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
      ItemDraft(ItemKind.Task, "Made up recycling", today, LocalTime(19, 0), repeatUnit = RecurrenceUnit.Week, repeatInterval = 2, remindBeforeMinutes = 60, keepReminding = true)

    val item = ItemForm.toItem(form, ItemForm.blank(), today)

    assertEquals("Week/2/", item.recurrence)
    assertEquals(60, item.remindBefore)
    assertEquals(30, item.repeatMinutes)
    assertEquals("Task", item.kind)
  }

  @Test
  fun a_monthly_repeat_keeps_its_day() {
    val item = ItemForm.toItem(ItemDraft(ItemKind.Reminder, "Made up rent", LocalDate(2026, 12, 31), repeatUnit = RecurrenceUnit.Month), ItemForm.blank(), today)

    assertEquals("Month/1/31", item.recurrence)
  }

  @Test
  fun fixing_a_typo_keeps_a_monthly_repeat_on_the_31st_after_a_short_month() {
    // Due on the 31st, it rolled over to Feb 28 and still means the 31st.
    val item = rent("2027-02-28", "Month/1/31").copy(title = "Made up rnet")

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(title = "Made up rent"), item, today)

    assertEquals("Month/1/31", saved.recurrence)
    assertEquals(LocalDate(2027, 3, 31), Recurrence.parse(saved.recurrence)!!.next(saved.dueOn!!, saved.dueOn!!))
  }

  @Test
  fun fixing_a_typo_keeps_a_moved_monthly_repeat_on_its_usual_day() {
    // Usually the 1st, moved once to the 3rd.
    val item = rent("2026-12-03", "Month/1/1", usual = "2026-12-01").copy(title = "Made up rnet")

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(title = "Made up rent"), item, today)

    assertEquals("Month/1/1", saved.recurrence)
    assertEquals("2026-12-01", saved.usualDate)
  }

  @Test
  fun a_new_interval_on_the_same_date_keeps_the_usual_day() {
    val rolled = rent("2027-02-28", "Month/1/31")
    assertEquals("Month/2/31", ItemForm.toItem(ItemForm.draftOf(rolled).copy(repeatInterval = 2), rolled, today).recurrence)

    val moved = rent("2026-12-03", "Week/1/", usual = "2026-12-01")
    assertEquals("Month/1/1", ItemForm.toItem(ItemForm.draftOf(moved).copy(repeatUnit = RecurrenceUnit.Month), moved, today).recurrence)
  }

  @Test
  fun a_new_date_is_the_repeats_new_day() {
    val item = rent("2026-12-03", "Month/1/1", usual = "2026-12-01")

    val saved = ItemForm.toItem(ItemForm.draftOf(item).copy(date = LocalDate(2026, 12, 15)), item, today)

    assertEquals("Month/1/15", saved.recurrence)
    assertNull(saved.usualDate)
  }

  @Test
  fun a_repeat_with_no_date_starts_today() {
    val item = ItemForm.toItem(ItemDraft(ItemKind.Task, "Made up stretch", null, repeatUnit = RecurrenceUnit.Day), ItemForm.blank(), today)

    assertEquals(today.toString(), item.dueDate)
    assertEquals("Day/1/", item.recurrence)
  }

  @Test
  fun a_long_title_is_cut_and_kept_whole_and_the_form_shows_it_whole_again() {
    val long = "Ask the made up office about the parking permit. " + List(20) { "More detail here." }.joinToString(" ")

    val item = ItemForm.toItem(draft(title = long), ItemForm.blank(), today)

    assertEquals("Ask the made up office about the parking permit.", item.title)
    assertEquals(long, item.body)
    assertEquals(long, ItemForm.draftOf(item).title)
  }

  @Test
  fun an_item_opens_as_it_was_saved() {
    val item =
      ItemEntity(id = 4, kind = "Event", title = "Made up club night", dueDate = "2026-11-02", dueTime = "18:00", endTime = "19:30", recurrence = "Week/2/", repeatMinutes = 30, remindBefore = 15)

    val draft = ItemForm.draftOf(item)

    assertEquals(ItemDraft(ItemKind.Event, "Made up club night", today, LocalTime(18, 0), LocalTime(19, 30), RecurrenceUnit.Week, 2, 15, true), draft)
    assertEquals(item, ItemForm.toItem(draft, item, today))
  }

  @Test
  fun only_a_task_can_go_without_a_date_so_another_kind_starts_today() {
    assertEquals(today, ItemForm.withKind(draft(), ItemKind.Reminder, today, dateChosen = false).date)
    // Back to a task, the date it was given goes; one picked by hand stays.
    val reminder = draft(ItemKind.Reminder, date = today)
    assertNull(ItemForm.withKind(reminder, ItemKind.Task, today, dateChosen = false).date)
    assertEquals(today, ItemForm.withKind(reminder, ItemKind.Task, today, dateChosen = true).date)
  }

  @Test
  fun a_passed_reminder_only_matters_when_it_was_touched() {
    val item = rent("2026-11-02", "Month/1/2").copy(dueTime = "09:00", remindBefore = 15)
    assertFalse(ItemForm.checksPassed(ItemForm.draftOf(item).copy(title = "Another title"), item))
    assertTrue(ItemForm.checksPassed(ItemForm.draftOf(item).copy(remindBeforeMinutes = 60), item))
    assertTrue(ItemForm.checksPassed(ItemForm.draftOf(item), null))
  }

  @Test
  fun the_repeat_reads_as_a_sentence() {
    assertEquals(listOf("None", "Days", "Weeks", "Months"), ItemForm.repeats.map(EditWords::repeatLabel))
    assertEquals("week", EditWords.repeatWord(RecurrenceUnit.Week, 1))
    assertEquals("weeks", EditWords.repeatWord(RecurrenceUnit.Week, 2))
    assertEquals("How many months", EditWords.howMany(RecurrenceUnit.Month))
  }

  @Test
  fun a_save_applies_only_what_the_form_changed_to_the_item_as_it_is_now() {
    val opened = ItemEntity(id = 7, kind = "Event", title = "Made up club", body = null, dueDate = "2026-11-03", dueTime = "18:00", endTime = "19:00")
    // Meanwhile on the PC: renamed, given a longer text, and done.
    val stored = opened.copy(title = "Made up chess club", body = "Made up chess club. Bring the made-up board.", done = true, doneAt = "2026-11-02T09:00:00")

    val later = ItemForm.applyEdit(ItemForm.draftOf(opened).copy(time = LocalTime(18, 30)), opened, stored, today)
    assertEquals("Made up chess club" to "Made up chess club. Bring the made-up board.", later.title to later.body)
    assertEquals("18:30" to "19:00", later.dueTime to later.endTime)
    assertTrue(later.done)
    assertEquals("2026-11-02T09:00:00", later.doneAt)

    // Nothing changed in the form leaves the stored row as it is.
    assertEquals(stored, ItemForm.applyEdit(ItemForm.draftOf(opened), opened, stored, today))

    // A title typed in the form wins, and a kind this phone doesn't know stays when the kind wasn't touched.
    val unknown = stored.copy(kind = "Madeup")
    val openedUnknown = opened.copy(kind = "Madeup")
    val renamed = ItemForm.applyEdit(ItemForm.draftOf(openedUnknown).copy(title = "Made up go club"), openedUnknown, unknown, today)
    assertEquals("Madeup" to "Made up go club", renamed.kind to renamed.title)
    assertNull(renamed.body)
  }

  @Test
  fun a_save_keeps_a_repeats_new_date_and_usual_date_unless_the_date_was_edited() {
    val opened = rent("2026-11-01", "Month/1/1")
    // Moved on elsewhere, after a one-off move to the 3rd.
    val stored = rent("2026-12-03", "Month/1/1", usual = "2026-12-01")
    val retitled = ItemForm.applyEdit(ItemForm.draftOf(opened).copy(title = "Made up rent due"), opened, stored, today)
    assertEquals(Triple("2026-12-03", "2026-12-01", "Month/1/1"), Triple(retitled.dueDate, retitled.usualDate, retitled.recurrence))

    val redated = ItemForm.applyEdit(ItemForm.draftOf(opened).copy(date = LocalDate(2026, 11, 5)), opened, stored, today)
    assertEquals(Triple("2026-11-05", null, "Month/1/5"), Triple(redated.dueDate, redated.usualDate, redated.recurrence))
  }

  private fun rent(due: String, repeat: String, usual: String? = null) =
    ItemEntity(id = 7, kind = "Reminder", title = "Made up rent", dueDate = due, recurrence = repeat, usualDate = usual)
}
