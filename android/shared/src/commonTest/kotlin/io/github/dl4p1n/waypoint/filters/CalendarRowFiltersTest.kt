package io.github.dl4p1n.waypoint.filters

import io.github.dl4p1n.waypoint.core.CalendarGroup
import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * To do's calendar rows under the filters (docs/design/general-calendar-plan.md 2.4): the Android app's CalendarFiltersTest,
 * moved here with the rule it tests. A calendar event's row has its calendar and course; a typed row has neither. All
 * made up.
 */
class CalendarRowFiltersTest {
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

  /** A typed row: no calendar, no course of its own. */
  private fun typed(filter: TodoFilter?, id: Long, filterId: Long? = null, standIns: Map<Long, StandIn> = emptyMap(), course: String? = null) =
    TodoFilters.matches(filter, id, filterId, null, course, filters, standIns)

  /** A calendar event's row, whose id is the occurrence's made negative. */
  private fun event(filter: TodoFilter?, id: Long, calendarId: Long, course: String? = null) =
    TodoFilters.matches(filter, -id, null, calendarId, course?.let(TodoFilters::shortCourse), filters)

  @Test
  fun calendarsComeFirstInScheduleOrderWithTheirGroupsUnderThemInNameOrder() {
    assertEquals(listOf("Made-up family", "ABC 300", "Made-up school", "MADE 101", "MADE 220", "Personal", "Chores"), filters.map { it.name })
    assertEquals(listOf(false, true, false, true, true, false, false), filters.map { it.nested })
    assertEquals(setOf("MADE 101", "MADE 220"), named("Made-up school").groups)
    assertEquals(7L, named("ABC 300").calendarId)
    assertEquals(1, filters.count { it.name == "MADE 101" })
  }

  @Test
  fun idsNeverClashWithStoredFiltersAndStayTheSame() {
    assertTrue(filters.filter { !it.source.stored }.all { it.id < 0 })
    assertEquals(filters.map { it.id }.toSet().size, filters.size)
    assertEquals(TodoFilters.groupFilterId("MADE 101"), named("MADE 101").id)
    assertEquals(TodoFilters.calendarFilterId(3), named("Made-up school").id)
    assertEquals("MADE 1010", TodoFilters.shortCourse(" MADE 1010 lab "))
  }

  @Test
  fun aCalendarHoldsItsEventsAndItsGroups() {
    val school = named("Made-up school")
    assertTrue(event(school, 1, 3))
    assertTrue(event(school, 2, 3, "MADE 101"))
    // A MADE 101 event from another calendar is in the group, so it's under the school calendar too.
    assertTrue(event(school, 3, 7, "MADE 101"))
    assertFalse(event(school, 4, 7))
    assertFalse(typed(school, 5))
  }

  @Test
  fun aGroupHoldsAnythingWithItsShortCourse() {
    val made101 = named("MADE 101")
    assertTrue(event(made101, 1, 3, "MADE 101"))
    assertTrue(event(made101, 2, 3, "MADE 101 - Fall 2026"))
    assertFalse(event(made101, 3, 3, "MADE 220"))
    assertFalse(event(made101, 4, 3))
  }

  @Test
  fun personalHoldsTypedItemsOnlyAndCalendarEventsAreUnderTheirCalendar() {
    assertTrue(typed(personal, 1))
    assertFalse(typed(personal, 2, chores.id))
    assertFalse(event(personal, 3, 3))
    assertFalse(event(personal, 4, 7, "ABC 300"))
    assertFalse(event(chores, 5, 3))
    assertTrue(event(null, 6, 3))
  }

  @Test
  fun aTypedItemStandingInForACalendarEventIsUnderThatCalendarAndItsGroupNotPersonal() {
    val standIns = mapOf(40L to StandIn(calendarId = 3, group = "MADE 101 - Fall 2026"))
    assertTrue(typed(named("Made-up school"), 40, standIns = standIns))
    assertTrue(typed(named("MADE 101"), 40, standIns = standIns))
    assertFalse(typed(named("Made-up family"), 40, standIns = standIns))
    assertFalse(typed(named("MADE 220"), 40, standIns = standIns))
    assertFalse(typed(personal, 40, standIns = standIns))
    // Without the stand-in it's an ordinary typed item.
    assertTrue(typed(personal, 40))
    // The ItemEntity form says the same.
    assertTrue(TodoFilters.matches(named("Made-up school"), ItemEntity(40, "Task", "Made-up paper"), filters, standIns))
  }

  @Test
  fun aStandInFiledUnderTheUsersOwnFilterStaysThereAndItsOwnCourseWins() {
    val standIns = mapOf(41L to StandIn(calendarId = 7, group = null))
    assertTrue(typed(chores, 41, chores.id, standIns))
    assertTrue(typed(named("Made-up family"), 41, chores.id, standIns))
    assertFalse(typed(personal, 41, chores.id, standIns))
    val elsewhere = mapOf(42L to StandIn(calendarId = 7, group = "MADE 101"))
    assertTrue(typed(named("MADE 220"), 42, standIns = elsewhere, course = "MADE 220"))
    assertFalse(typed(named("MADE 101"), 42, standIns = elsewhere, course = "MADE 220"))
  }

  @Test
  fun aStandInShowsUnderItsCalendarOnWeek() {
    val paper = ItemEntity(43, "Task", "Made-up paper")
    val standIns = mapOf(43L to StandIn(calendarId = 3, group = "MADE 101"))
    assertTrue(TodoFilters.showsOnWeek(named("Made-up school"), filters, paper, null, null, standIns = standIns))
    assertFalse(TodoFilters.showsOnWeek(personal, filters, paper, null, null, standIns = standIns))
  }
}
