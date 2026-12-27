package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.todo.RescheduleChoice
import io.github.dl4p1n.waypoint.todo.RowAction
import io.github.dl4p1n.waypoint.todo.RowActionGroup
import io.github.dl4p1n.waypoint.todo.RowActions
import io.github.dl4p1n.waypoint.todo.RowSelection
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RowActionsTest {
  private val today = LocalDate.of(2026, 12, 8)
  private val open = Item(1, ItemKind.Reminder, "Call home", today, LocalTime.of(18, 0))

  private fun words(item: Item, canMove: Boolean = false) = RowActions.forItem(item, canMove).map { RowActions.label(it) }

  @Test
  fun an_open_row_offers_the_pcs_words_in_its_order() {
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy title", "Delete"), words(open))
  }

  @Test
  fun an_open_row_offers_the_pcs_two_ways_to_start_after_mark_done() {
    val words = RowActions.forItem(open, start = true).map { RowActions.label(it) }
    assertEquals(listOf("Mark done", "Start now", "Start with a tiny step", "Reschedule", "Rename", "Edit", "Stop reminders", "Copy title", "Delete"), words)
    assertEquals(listOf("Reopen", "Copy title", "Delete"), RowActions.forItem(open.copy(done = true), start = true, paused = true).map { RowActions.label(it) })
  }

  @Test
  fun the_paused_sessions_row_offers_to_pick_it_up_first() {
    val actions = RowActions.forItem(open, start = true, paused = true)
    assertEquals(listOf("Pick up where I left off", "Mark done", "Start now", "Start with a tiny step"), actions.take(4).map { RowActions.label(it) })
    assertEquals(setOf(RowActionGroup.Do), actions.take(4).map(RowActions::groupOf).toSet())
  }

  @Test
  fun stop_reminders_shows_for_every_open_row() {
    assertTrue("Stop reminders" in words(Item(2, ItemKind.Task, "Errand")))
  }

  @Test
  fun move_to_filter_shows_for_a_top_row_when_there_is_a_filter_to_move_to() {
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Move to filter", "Stop reminders", "Copy title", "Delete"), words(open, canMove = true))
    assertFalse("Move to filter" in words(open.copy(parentItemId = 9), canMove = true))
  }

  @Test
  fun a_long_capture_offers_its_full_text_before_copy_title() {
    val long = open.copy(body = "The whole long text")
    assertEquals(listOf("Mark done", "Reschedule", "Rename", "Edit", "Stop reminders", "Show full text", "Copy title", "Delete"), words(long))
    assertEquals("Hide full text", RowActions.label(RowAction.FullText, expanded = true))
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
  fun reschedule_and_move_to_filter_open_lists_of_their_own() {
    assertTrue(RowActions.hasSubmenu(RowAction.Reschedule))
    assertTrue(RowActions.hasSubmenu(RowAction.MoveToFilter))
    assertFalse(RowActions.hasSubmenu(RowAction.Rename))
    assertEquals(listOf("Today", "Tomorrow", "Next week", "Pick a date..."), RescheduleChoice.entries.map { it.label })
    assertEquals(today.plusDays(7), RowActions.dateFor(RescheduleChoice.NextWeek, today))
    assertEquals(null, RowActions.dateFor(RescheduleChoice.PickADate, today))
  }

  @Test
  fun several_open_rows_can_be_done_moved_or_deleted() {
    val both = listOf(open, Item(2, ItemKind.Task, "Errand"))
    assertEquals(listOf("Mark 2 done", "Reschedule 2", "Delete 2"), RowActions.forSeveral(both).map { RowActions.labelForSeveral(it, 2) })
  }

  @Test
  fun with_a_done_row_among_them_several_rows_can_only_be_deleted() {
    val mixed = listOf(open, Item(2, ItemKind.Task, "Errand", done = true))
    assertEquals(listOf(RowAction.Delete), RowActions.forSeveral(mixed))
    assertEquals(emptyList<RowAction>(), RowActions.forSeveral(emptyList()))
  }

  @Test
  fun several_rows_messages_read_as_on_the_pc() {
    assertEquals("Marked 3 done.", RowActions.markedSeveral(3))
    assertEquals("Deleted 3.", RowActions.deletedSeveral(3))
    assertEquals("Moved 3 to Friday, Dec 11.", RowActions.movedSeveral(3, LocalDate.of(2026, 12, 11)))
  }
}

class RowSelectionTest {
  @Test
  fun a_tap_picks_one_row_and_a_second_tap_lets_go() {
    val one = RowSelection().tap(1)
    assertEquals(setOf(1L), one.ids)
    assertFalse(one.picking)
    assertEquals(setOf(2L), one.tap(2).ids)
    assertEquals(emptySet<Long>(), one.tap(1).ids)
  }

  @Test
  fun a_long_press_starts_picking_several_and_taps_then_add_or_take_away() {
    val started = RowSelection().tap(5).longPress(1)
    assertEquals(setOf(1L), started.ids)
    assertTrue(started.picking)

    val two = started.tap(2)
    assertEquals(setOf(1L, 2L), two.ids)
    assertTrue(two.isSeveral(1))
    assertFalse(two.isSeveral(3))

    val three = two.longPress(3)
    assertEquals(3, three.count)
    assertEquals(setOf(1L, 3L), three.tap(2).ids)
  }

  @Test
  fun taking_the_last_one_away_stops_picking() {
    val none = RowSelection().longPress(1).tap(1)
    assertEquals(0, none.count)
    assertFalse(none.picking)
    assertEquals(setOf(4L), none.tap(4).ids)
    assertFalse(none.tap(4).picking)
  }

  @Test
  fun one_row_alone_is_not_several() {
    assertFalse(RowSelection().longPress(1).isSeveral(1))
  }

  @Test
  fun rows_no_longer_shown_drop_out() {
    val picked = RowSelection().longPress(1).tap(2)
    assertEquals(setOf(2L), picked.keep(setOf(2, 3)).ids)
    assertTrue(picked.keep(setOf(2, 3)).picking)
    assertFalse(picked.keep(setOf(3)).picking)
    assertTrue(picked.keep(setOf(1, 2)) === picked)
  }
}
