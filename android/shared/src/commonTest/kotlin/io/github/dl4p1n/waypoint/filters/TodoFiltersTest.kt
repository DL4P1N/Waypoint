package io.github.dl4p1n.waypoint.filters

import io.github.dl4p1n.waypoint.core.CalendarGroup
import io.github.dl4p1n.waypoint.core.StandInRow
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.TodoFilterEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The filter parts of the Android app's TodoFiltersTest, with the calendar filters and Week's rules, on both phones. */
class TodoFiltersTest {
  private val personal = TodoFilter(1, "Personal", FilterSource.Personal, 0)
  private val work = TodoFilter(2, "Work", FilterSource.Custom, 1)
  private val home = TodoFilter(3, "Home", FilterSource.Custom, 2)
  private val filters = listOf(home, work, personal)

  private fun item(id: Long, title: String, filterId: Long? = null) = ItemEntity(id, "Task", title, filterId = filterId)

  @Test
  fun searchNeedsEveryWordInTheTitleOrAStepsTitle() {
    val essay = item(1, "Made-up essay")
    assertTrue(TodoFilters.matchesSearch("", essay))
    assertTrue(TodoFilters.matchesSearch("ESSAY made", essay))
    assertFalse(TodoFilters.matchesSearch("essay sources", essay))
    assertTrue(TodoFilters.matchesSearch("essay sources", essay, listOf(item(2, "Find sources"))))
  }

  @Test
  fun countsAreOfOpenRowsAndShowBesideTheName() {
    val counts = TodoFilters.counts(filters, listOf(FiledRow(1, null), FiledRow(2, 2), FiledRow(3, 2), FiledRow(4, 99)))
    assertEquals(mapOf(1L to 2, 2L to 2, 3L to 0), counts)
    assertEquals("Work  \u00b7  2", TodoFilters.label(work, 2))
    assertEquals("Home", TodoFilters.label(home, 0))
  }

  @Test
  fun aNewFilterNeedsANameNobodyHas() {
    assertEquals("A filter needs a name.", TodoFilters.problem("  ", filters))
    assertEquals("The name work is already used.", TodoFilters.problem(" work ", filters))
    assertNull(TodoFilters.problem("School", filters))
  }

  @Test
  fun aRowCanMoveToPersonalOrOneOfYourOwnButNotWhereItIs() {
    assertEquals(listOf("Work", "Home"), TodoFilters.moveChoices(null, filters).map { it.name })
    assertEquals(listOf("Personal", "Home"), TodoFilters.moveChoices(2, filters).map { it.name })
    assertTrue(TodoFilters.canMove(item(1, "a"), filters))
    assertFalse(TodoFilters.canMove(item(1, "a").copy(done = true), filters))
    assertFalse(TodoFilters.canMove(item(1, "a").copy(parentItemId = 5), filters))
    assertFalse(TodoFilters.canMove(item(1, "a"), listOf(personal)))
    assertEquals("Removed Work. Its items are under Personal now.", TodoFilters.removed(work))
    assertEquals("Moved Made-up report to Work", TodoFilters.moved("Made-up report", work))
  }

  @Test
  fun personalComesFirstThenTheUsersOwnInOrder() {
    assertEquals(listOf("Personal", "Work", "Home"), TodoFilters.ordered(filters).map { it.name })
  }

  @Test
  fun allLetsEverythingThrough() {
    assertTrue(TodoFilters.matches(null, item(1, "a", 2), filters))
  }

  @Test
  fun personalHoldsWhatIsNotFiledAndAFilterHoldsItsOwn() {
    val loose = item(1, "loose")
    val filed = item(2, "filed", 2)
    assertTrue(TodoFilters.matches(personal, loose, filters))
    assertFalse(TodoFilters.matches(personal, filed, filters))
    assertTrue(TodoFilters.matches(work, filed, filters))
    assertFalse(TodoFilters.matches(home, filed, filters))
  }

  @Test
  fun itemsOfARemovedFilterShowUnderPersonal() {
    val orphan = item(1, "orphan", 9)
    assertTrue(TodoFilters.matches(personal, orphan, filters))
    assertEquals(personal, TodoFilters.placeOf(orphan, filters))
  }

  @Test
  fun calendarsComeFirstWithTheirGroupsUnderThemThenPersonalAndTheUsersOwn() {
    val made =
      TodoFilters.calendarFilters(
        listOf(FilterCalendar(8, "Made-up school", 1), FilterCalendar(5, "Made-up work", 0)),
        listOf(CalendarGroup(8, "MATH 221 - Fall 2026"), CalendarGroup(8, "cs 220"), CalendarGroup(5, "MATH 221"), CalendarGroup(8, " ")),
      )
    val ordered = TodoFilters.ordered(filters + made)
    assertEquals(listOf("Made-up work", "MATH 221", "Made-up school", "cs 220", "Personal", "Work", "Home"), ordered.map { it.name })
    // MATH 221 is found in both, so it sits under the calendar first in the list.
    assertEquals(setOf("MATH 221"), ordered[0].groups)
    assertEquals(5L, ordered[1].calendarId)
    assertTrue(ordered[1].nested)
    assertEquals(-8L, ordered[2].id)
    assertEquals(TodoFilters.groupFilterId("cs 220"), ordered[3].id)
  }

  @Test
  fun aGroupFilterIdIsTheSameOnBothPhones() {
    // The JVM's "CS 220".hashCode(), as Android works it out.
    assertEquals(-1101507436096L, TodoFilters.groupFilterId("CS 220"))
    assertEquals("CS 220", TodoFilters.shortCourse(" CS 220 - Fall 2026 "))
    assertEquals("Book club", TodoFilters.shortCourse("Book club"))
  }

  @Test
  fun aTypedItemThatStandsInForAnEventIsUnderItsCalendarAndGroup() {
    val school = TodoFilter(-8, "Made-up school", FilterSource.Calendar, calendarId = 8, groups = setOf("CS 220"))
    val group = TodoFilter(TodoFilters.groupFilterId("CS 220"), "CS 220", FilterSource.Group, calendarId = 8, group = "CS 220")
    val all = listOf(school, group, personal)
    val standIns = TodoFilters.standIns(listOf(StandInRow(4, 9, null, 1), StandInRow(4, 8, "CS 220 - Fall 2026", 0)))
    assertEquals(StandIn(8, "CS 220 - Fall 2026"), standIns[4])

    val paper = item(4, "Paper 2")
    assertTrue(TodoFilters.matches(school, paper, all, standIns))
    assertTrue(TodoFilters.matches(group, paper, all, standIns))
    assertFalse(TodoFilters.matches(personal, paper, all, standIns))
    assertTrue(TodoFilters.matches(personal, item(5, "Laundry"), all, standIns))
  }

  @Test
  fun onWeekPersonalHoldsTypedItemsTheRegularScheduleAndShifts() {
    val school = TodoFilter(-8, "Made-up school", FilterSource.Calendar, calendarId = 8, groups = setOf("CS 220"))
    val all = listOf(school, personal, work)
    // A calendar event: under its calendar, or a calendar holding its group; under Personal only as a shift.
    assertTrue(TodoFilters.showsOnWeek(school, all, null, 8, null))
    assertTrue(TodoFilters.showsOnWeek(school, all, null, 9, "CS 220-01"))
    assertFalse(TodoFilters.showsOnWeek(school, all, null, 9, "MATH 221"))
    assertFalse(TodoFilters.showsOnWeek(personal, all, null, 9, null))
    assertTrue(TodoFilters.showsOnWeek(personal, all, null, 9, null, shift = true))
    assertFalse(TodoFilters.showsOnWeek(work, all, null, 9, null, shift = true))
    // The regular schedule is Personal's.
    assertTrue(TodoFilters.showsOnWeek(personal, all, null, null, null, regular = true))
    assertFalse(TodoFilters.showsOnWeek(school, all, null, null, null, regular = true))
    // A typed item goes by its own filter.
    assertTrue(TodoFilters.showsOnWeek(work, all, item(1, "Report", 2), null, null))
    assertTrue(TodoFilters.showsOnWeek(null, all, null, null, null))
  }

  /** Filters the PC makes with a source this phone doesn't know (Class, Group) are left out instead of stopping To do. */
  @Test
  fun knownSourcesReadAsFiltersAndThePcsClassAndGroupFiltersAreSkipped() {
    fun row(source: String) = TodoFilterEntity(id = 4, name = "Made-up filter", source = source, position = 2)
    assertEquals(FilterSource.Personal, row("Personal").toFilter()!!.source)
    assertEquals(FilterSource.Custom, row("Custom").toFilter()!!.source)
    assertNull(row("Class").toFilter())
    assertNull(row("Group").toFilter())
    assertNull(row("").toFilter())
  }
}
