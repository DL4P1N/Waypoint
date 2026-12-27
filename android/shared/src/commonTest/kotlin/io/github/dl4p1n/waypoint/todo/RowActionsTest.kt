package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** A row's menu on the database's own rows, as both phones offer it, in the PC's order and words. All made up. */
class RowActionsTest {
  private val today = LocalDate(2026, 12, 8)
  private val open = ItemEntity(id = 1, kind = "Reminder", title = "Made-up call home", dueDate = "2026-12-08", dueTime = "18:00")

  private fun words(item: ItemEntity, canMove: Boolean = false, waiting: Boolean = false) = RowActions.forItem(item, canMove, waiting).map { RowActions.label(it) }

  @Test
  fun an_open_row_offers_the_pcs_words_in_its_order() {
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy title", "Delete"), words(open))
  }

  @Test
  fun a_task_can_wait_on_someone_and_one_that_waits_has_its_follow_up_lines() {
    val task = open.copy(kind = "Task")
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Waiting on someone...", "Copy title", "Delete"), words(task))
    assertEquals(
      listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy follow-up draft", "Still waiting", "Not waiting anymore", "Copy title", "Delete"),
      words(task, waiting = true),
    )
  }

  @Test
  fun a_repeating_row_can_be_marked_as_a_dose_and_a_dose_says_took_it() {
    val repeating = open.copy(recurrence = "Day/1/")
    assertTrue("Mark as a dose" in words(repeating))
    assertFalse("Mark as a dose" in words(open))
    assertEquals("Took it", RowActions.label(RowAction.Done, dose = true))
    assertEquals("Not a dose", RowActions.label(RowAction.Dose, dose = true))
  }

  @Test
  fun move_to_filter_shows_for_a_top_row_when_there_is_a_filter_to_move_to() {
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Move to filter", "Stop reminders", "Copy title", "Delete"), words(open, canMove = true))
    assertFalse("Move to filter" in words(open.copy(parentItemId = 9), canMove = true))
  }

  @Test
  fun a_long_capture_offers_its_full_text_before_copy_title() {
    val long = open.copy(body = "The whole long made-up text")
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Show full text", "Copy title", "Delete"), words(long))
    assertEquals("Hide full text", RowActions.label(RowAction.FullText, expanded = true))
    assertEquals(listOf("Reopen", "Show full text", "Copy title", "Delete"), words(long.copy(done = true)))
  }

  @Test
  fun a_done_row_offers_reopen_copy_title_and_delete() {
    assertEquals(listOf("Reopen", "Copy title", "Delete"), words(open.copy(done = true)))
  }

  @Test
  fun the_menu_parts_run_from_doing_to_changing_to_copying_to_delete() {
    val groups = RowActions.forItem(open.copy(body = "x"), canMove = true).map(RowActions::groupOf).distinct()
    assertEquals(listOf(RowActionGroup.Do, RowActionGroup.Change, RowActionGroup.Copy, RowActionGroup.Remove), groups)
  }

  @Test
  fun reschedule_offers_today_tomorrow_next_week_and_a_date() {
    assertTrue(RowActions.hasSubmenu(RowAction.Reschedule))
    assertFalse(RowActions.hasSubmenu(RowAction.Rename))
    assertEquals(listOf("Today", "Tomorrow", "Next week", "Pick a date..."), RescheduleChoice.entries.map { it.label })
    assertEquals(today, RowActions.dateFor(RescheduleChoice.Today, today))
    assertEquals(LocalDate(2026, 12, 9), RowActions.dateFor(RescheduleChoice.Tomorrow, today))
    assertEquals(LocalDate(2026, 12, 15), RowActions.dateFor(RescheduleChoice.NextWeek, today))
    assertNull(RowActions.dateFor(RescheduleChoice.PickADate, today))
  }

  @Test
  fun several_open_rows_can_be_done_moved_or_deleted_and_with_a_done_one_only_deleted() {
    val errand = ItemEntity(id = 2, kind = "Task", title = "Made-up errand")
    assertEquals(listOf("Mark 2 done", "Reschedule 2", "Delete 2"), RowActions.forSeveral(listOf(open, errand)).map { RowActions.labelForSeveral(it, 2) })
    assertEquals(listOf(RowAction.Delete), RowActions.forSeveral(listOf(open, errand.copy(done = true))))
    assertEquals(emptyList(), RowActions.forSeveral(emptyList()))
  }

  @Test
  fun several_rows_messages_read_as_on_the_pc() {
    assertEquals("Marked 3 done.", RowActions.markedSeveral(3))
    assertEquals("Deleted 3.", RowActions.deletedSeveral(3))
    assertEquals("Moved 3 to Friday, Dec 11.", RowActions.movedSeveral(3, LocalDate(2026, 12, 11)))
    assertEquals("Moved Made-up rent to Fri, Dec 11 5:30 PM", TodoWords.moved("Made-up rent", LocalDate(2026, 12, 11), LocalTime(17, 30)))
    assertEquals("Moved Made-up rent to Fri, Dec 11", TodoWords.moved("Made-up rent", LocalDate(2026, 12, 11), null))
    assertEquals("2 selected", TodoWords.selected(2))
  }

  @Test
  fun a_tap_picks_one_row_a_second_lets_go_and_a_long_press_picks_several() {
    val one = RowSelection().tap(1)
    assertEquals(setOf(1L), one.ids)
    assertFalse(one.picking)
    assertEquals(RowSelection.None, one.tap(1))
    assertEquals(setOf(2L), one.tap(2).ids)

    val several = RowSelection().longPress(1).tap(2).longPress(3)
    assertEquals(setOf(1L, 2L, 3L), several.ids)
    assertTrue(several.picking && several.isSeveral(2))
    assertEquals(setOf(1L, 3L), several.tap(2).ids)
    assertFalse(several.tap(1).tap(2).tap(3).picking)
    // A row that left the list drops out, so nothing reaches one that's hidden.
    assertEquals(setOf(1L), several.keep(setOf(1L, 9L)).ids)
    assertEquals(RowSelection.None, several.keep(emptySet()))
  }

  @Test
  fun moving_keeps_the_time_unless_one_is_picked_and_an_event_keeps_its_length() {
    val event = ItemEntity(id = 3, kind = "Event", title = "Made-up recital", dueDate = "2026-12-08", dueTime = "14:00", endTime = "15:30")
    val day = LocalDate(2026, 12, 10)
    assertEquals(event.copy(dueDate = "2026-12-10"), Reschedule.moved(event, day, null))
    assertEquals(event.copy(dueDate = "2026-12-10", dueTime = "17:00", endTime = "18:30"), Reschedule.moved(event, day, LocalTime(17, 0)))
    // One with no time takes the time picked, and has no end to move.
    val task = ItemEntity(id = 4, kind = "Task", title = "Made-up errand")
    assertEquals(task.copy(dueDate = "2026-12-10", dueTime = "09:00"), Reschedule.moved(task, day, LocalTime(9, 0)))
    // A repeating one keeps its usual time, so it's never asked for one.
    val weekly = event.copy(recurrence = "Week/1/")
    assertFalse(Reschedule.asksForTime(weekly))
    assertTrue(Reschedule.asksForTime(event))
    assertEquals(weekly.copy(dueDate = "2026-12-10"), Reschedule.moved(weekly, day, LocalTime(17, 0)))
  }
}
