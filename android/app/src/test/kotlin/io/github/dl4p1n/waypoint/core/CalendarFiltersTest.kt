package io.github.dl4p1n.waypoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calendar filters with their course groups nested under them (docs/general-calendar-plan.md 2.4), all made up. */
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
  fun calendars_come_first_in_schedule_order_with_their_groups_under_them_in_name_order() {
    assertEquals(
      listOf("Made-up family", "ABC 300", "Made-up school", "MADE 101", "MADE 220", "Personal", "Chores"),
      filters.map { it.name },
    )
    assertEquals(listOf(false, true, false, true, true, false, false), filters.map { it.nested })
    assertEquals(setOf("MADE 101", "MADE 220"), named("Made-up school").groups)
  }

  @Test
  fun a_group_in_several_calendars_nests_under_the_first_in_list_order() {
    assertEquals(7L, named("ABC 300").calendarId)
    assertEquals(setOf("ABC 300"), named("Made-up family").groups)
  }

  @Test
  fun groups_are_shortened_to_their_course_code() {
    assertEquals("MADE 101", TodoFilters.shortCourse("MADE 101 - Fall 2026"))
    assertEquals("MADE 1010", TodoFilters.shortCourse(" MADE 1010 lab "))
    assertEquals("Book club", TodoFilters.shortCourse("Book club"))
    assertEquals(1, filters.count { it.name == "MADE 101" })
  }

  @Test
  fun ids_never_clash_with_stored_filters_and_stay_the_same() {
    assertTrue(filters.filter { !it.source.stored }.all { it.id < 0 })
    assertEquals(filters.map { it.id }.toSet().size, filters.size)
    assertEquals(TodoFilters.groupFilterId("MADE 101"), named("MADE 101").id)
    assertEquals(TodoFilters.calendarFilterId(3), named("Made-up school").id)
  }

  @Test
  fun a_calendar_holds_its_events_and_its_groups() {
    val school = named("Made-up school")
    assertTrue(TodoFilters.matches(school, event(1, 3), filters))
    assertTrue(TodoFilters.matches(school, event(2, 3, "MADE 101"), filters))
    // A MADE 101 event from another calendar is in the group, so it's under the school calendar too.
    assertTrue(TodoFilters.matches(school, event(3, 7, "MADE 101"), filters))
    assertFalse(TodoFilters.matches(school, event(4, 7), filters))
    assertFalse(TodoFilters.matches(school, typed(5), filters))
  }

  @Test
  fun a_group_holds_anything_with_its_short_course() {
    val made101 = named("MADE 101")
    assertTrue(TodoFilters.matches(made101, event(1, 3, "MADE 101"), filters))
    assertTrue(TodoFilters.matches(made101, event(2, 3, "MADE 101 - Fall 2026"), filters))
    assertFalse(TodoFilters.matches(made101, event(3, 3, "MADE 220"), filters))
    assertFalse(TodoFilters.matches(made101, event(4, 3), filters))
  }

  @Test
  fun personal_holds_typed_items_only_and_calendar_events_are_under_their_calendar() {
    assertTrue(TodoFilters.matches(personal, typed(1), filters))
    assertFalse(TodoFilters.matches(personal, typed(2, chores.id), filters))
    assertFalse(TodoFilters.matches(personal, event(3, 3), filters))
    assertFalse(TodoFilters.matches(personal, event(4, 7, "ABC 300"), filters))
    assertFalse(TodoFilters.matches(chores, event(5, 3), filters))
    assertTrue(TodoFilters.matches(null, event(6, 3), filters))
  }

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
  fun week_shows_a_calendars_events_and_personal_shows_typed_items_regular_entries_and_shifts() {
    val school = named("Made-up school")
    val made220 = named("MADE 220")
    assertTrue(TodoFilters.showsOnWeek(school, filters, null, 3, null))
    assertTrue(TodoFilters.showsOnWeek(school, filters, null, 7, "MADE 101 - Fall 2026"))
    assertFalse(TodoFilters.showsOnWeek(school, filters, typed(1), null, null))
    assertFalse(TodoFilters.showsOnWeek(school, filters, null, null, null, regular = true))
    assertTrue(TodoFilters.showsOnWeek(made220, filters, null, 3, "MADE 220"))
    assertFalse(TodoFilters.showsOnWeek(made220, filters, null, 3, null))
    assertTrue(TodoFilters.showsOnWeek(personal, filters, typed(1), null, null))
    assertTrue(TodoFilters.showsOnWeek(personal, filters, null, null, null, regular = true))
    assertTrue(TodoFilters.showsOnWeek(personal, filters, null, 7, null, shift = true))
    assertFalse(TodoFilters.showsOnWeek(personal, filters, null, 7, null))
    assertTrue(TodoFilters.showsOnWeek(null, filters, null, 7, null))
  }
}
