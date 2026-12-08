package io.github.dl4p1n.waypoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodoFiltersTest {
  private val personal = TodoFilter(1, "Personal", FilterSource.Personal, 0)
  private val work = TodoFilter(2, "Work", FilterSource.Custom, 1)
  private val home = TodoFilter(3, "Home", FilterSource.Custom, 2)
  private val filters = listOf(home, work, personal)

  private fun item(id: Long, title: String, filterId: Long? = null, done: Boolean = false) = Item(id, ItemKind.Task, title, filterId = filterId, done = done)

  @Test
  fun personal_comes_first_then_the_users_own_in_order() {
    assertEquals(listOf("Personal", "Work", "Home"), TodoFilters.ordered(filters).map { it.name })
  }

  @Test
  fun all_lets_everything_through() {
    assertTrue(TodoFilters.matches(null, item(1, "a", 2), filters))
  }

  @Test
  fun personal_holds_what_is_not_filed_and_a_filter_holds_its_own() {
    val loose = item(1, "loose")
    val filed = item(2, "filed", 2)
    assertTrue(TodoFilters.matches(personal, loose, filters))
    assertFalse(TodoFilters.matches(personal, filed, filters))
    assertTrue(TodoFilters.matches(work, filed, filters))
    assertFalse(TodoFilters.matches(home, filed, filters))
  }

  @Test
  fun items_of_a_removed_filter_show_under_personal() {
    val orphan = item(1, "orphan", 9)
    assertTrue(TodoFilters.matches(personal, orphan, filters))
    assertEquals(personal, TodoFilters.placeOf(orphan, filters))
  }

  @Test
  fun search_needs_every_word_in_the_title_or_a_step_in_any_order() {
    val essay = item(1, "Essay draft for English")
    assertTrue(TodoFilters.matchesSearch("", essay))
    assertTrue(TodoFilters.matchesSearch("english ESSAY", essay))
    assertFalse(TodoFilters.matchesSearch("essay math", essay))
    assertTrue(TodoFilters.matchesSearch("outline", essay, listOf(item(2, "Make an outline"))))
  }

  @Test
  fun counts_are_open_top_rows_and_labels_show_them() {
    val items = listOf(item(1, "a"), item(2, "b", 2), item(3, "c", 2, done = true), item(4, "step", 2).copy(parentItemId = 2))
    val counts = TodoFilters.counts(filters, items)
    assertEquals(1, counts[1])
    assertEquals(1, counts[2])
    assertEquals(0, counts[3])
    assertEquals("Personal  ·  10", TodoFilters.label(personal, 10))
    assertEquals("Home", TodoFilters.label(home, 0))
  }

  @Test
  fun a_new_filter_needs_a_name_not_already_used() {
    assertEquals("A filter needs a name.", TodoFilters.problem("  ", filters))
    assertEquals("The name work is already used.", TodoFilters.problem(" work ", filters))
    assertNull(TodoFilters.problem("Errands", filters))
  }

  @Test
  fun a_row_can_move_to_any_filter_but_its_own_with_personal_only_from_one_of_its_own() {
    assertEquals(listOf("Work", "Home"), TodoFilters.moveChoices(item(1, "loose"), filters).map { it.name })
    assertEquals(listOf("Personal", "Home"), TodoFilters.moveChoices(item(2, "filed", 2), filters).map { it.name })
    assertTrue(TodoFilters.canMove(item(1, "loose"), filters))
    assertFalse(TodoFilters.canMove(item(1, "loose"), listOf(personal)))
    assertFalse(TodoFilters.canMove(item(1, "step").copy(parentItemId = 4), filters))
  }

  @Test
  fun messages_read_as_on_the_pc() {
    assertEquals("Removed Work. Its items are under Personal now.", TodoFilters.removed(work))
    assertEquals("Moved Errand to Work", TodoFilters.moved("Errand", work))
  }
}
