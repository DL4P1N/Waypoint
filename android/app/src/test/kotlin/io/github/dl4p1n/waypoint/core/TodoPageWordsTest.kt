package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.FilterSource
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class TodoPageWordsTest {
  @Test
  fun the_top_bar_says_the_date_as_the_pc_does() {
    assertEquals("Tuesday, December 8", TodoPageWords.topDate(LocalDate.of(2026, 12, 8)))
  }

  @Test
  fun the_empty_page_says_why_it_is_empty() {
    val work = TodoFilter(2, "Work", FilterSource.Custom)
    assertEquals("Nothing matches that search.", TodoPageWords.empty("milk", work, true))
    assertEquals("Nothing for Work.", TodoPageWords.empty("", work, true))
    assertEquals("Nothing on To do yet.", TodoPageWords.empty("", null, true))
    assertEquals("Nothing on To do yet. Type anything in the box below, or press +.", TodoPageWords.empty(" ", null, false))
  }

  @Test
  fun the_setup_card_shows_only_on_a_fresh_copy() {
    assertEquals(SetupCard.SHOWING, SetupCard.decide(null, hasItems = false))
    assertEquals(SetupCard.DONE, SetupCard.decide(null, hasItems = true))
    assertEquals(SetupCard.DONE, SetupCard.decide(SetupCard.DONE, hasItems = false))
    assertEquals(SetupCard.SHOWING, SetupCard.decide(SetupCard.SHOWING, hasItems = true))
  }

  @Test
  fun its_first_task_line_goes_once_there_is_something_on_to_do() {
    assertEquals(listOf("Add your first task with +, or type anything in the box below"), SetupCard.lines(SetupCard.SHOWING, hasItems = false).map { it.label })
    assertEquals(emptyList<SetupLine>(), SetupCard.lines(SetupCard.SHOWING, hasItems = true))
    assertEquals(emptyList<SetupLine>(), SetupCard.lines(SetupCard.DONE, hasItems = false))
  }
}
