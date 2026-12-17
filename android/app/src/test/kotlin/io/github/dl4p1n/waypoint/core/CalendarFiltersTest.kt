package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.FilterCalendar
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.StandIn
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * To do's counts and Move to filter with calendar rows and stand-ins, on Android's Item rows (docs/design/general-calendar-plan.md
 * 2.4), all made up. Which filter holds which row is the shared TodoFilters' and is tested with it (CalendarRowFiltersTest).
 */
class CalendarFiltersTest {
  private val personal = TodoFilter(1, "Personal", FilterSource.Personal, 0)
  private val chores = TodoFilter(2, "Chores", FilterSource.Custom, 1)

  // Made-up school is second in Settings -> Schedule, though its id is lower.
  private val family = FilterCalendar(7, "Made-up family", position = 0)
  private val school = FilterCalendar(3, "Made-up school", position = 1)
  private val found =
    listOf(
      CalendarGroup(3, "MADE 220"),
      CalendarGroup(3, "MADE 101 - Fall 2026"),
      CalendarGroup(3, "MADE 101"),
      // In both calendars: it goes under the first in list order, the family one.
      CalendarGroup(3, "ABC 300"),
      CalendarGroup(7, "ABC 300"),
      // A calendar that isn't in the list any more is left out.
      CalendarGroup(99, "XYZ 100"),
    )
  private val filters = TodoFilters.ordered(listOf(chores, personal) + TodoFilters.calendarFilters(listOf(school, family), found))

  private fun named(name: String) = filters.first { it.name == name }

  private fun typed(id: Long, filterId: Long? = null, done: Boolean = false) = Item(id, ItemKind.Task, "Made-up task $id", filterId = filterId, done = done)

  private fun event(id: Long, calendarId: Long, course: String? = null, done: Boolean = false) =
    Item(-id, ItemKind.Deadline, "Made-up event $id", calendarId = calendarId, course = course, done = done)

  @Test
  fun counts_are_the_open_top_rows_each_holds() {
    val items =
      listOf(
        typed(1),
        typed(2, chores.id),
        event(3, 3, "MADE 101"),
        event(4, 3, "MADE 220"),
        event(5, 3, "MADE 220", done = true),
        event(6, 7, "ABC 300"),
        event(7, 7),
      )
    val counts = TodoFilters.counts(filters, items)
    assertEquals(2, counts[named("Made-up school").id])
    assertEquals(1, counts[named("MADE 101").id])
    assertEquals(1, counts[named("MADE 220").id])
    assertEquals(2, counts[named("Made-up family").id])
    assertEquals(1, counts[named("ABC 300").id])
    assertEquals(1, counts[personal.id])
    assertEquals(1, counts[chores.id])
    assertEquals("Made-up school  ·  2", TodoFilters.label(named("Made-up school"), 2))
    assertEquals("Nothing for Made-up school.", TodoPageWords.empty("", named("Made-up school"), false))
  }

  @Test
  fun move_to_filter_lists_only_personal_and_the_users_own() {
    assertEquals(listOf("Chores"), TodoFilters.moveChoices(typed(1), filters).map { it.name })
    assertEquals(listOf("Personal"), TodoFilters.moveChoices(typed(2, chores.id), filters).map { it.name })
  }

  @Test
  fun a_typed_item_standing_in_for_a_calendar_event_counts_under_that_calendar_not_personal() {
    val paper = typed(40)
    val standIns = mapOf(40L to StandIn(calendarId = 3, group = "MADE 101 - Fall 2026"))
    assertEquals(1, TodoFilters.counts(filters, listOf(paper), standIns)[named("Made-up school").id])
    assertEquals(1, TodoFilters.counts(filters, listOf(paper), standIns)[named("MADE 101").id])
    assertEquals(0, TodoFilters.counts(filters, listOf(paper), standIns)[personal.id])
    assertEquals(1, TodoFilters.counts(filters, listOf(paper))[personal.id])
  }
}
