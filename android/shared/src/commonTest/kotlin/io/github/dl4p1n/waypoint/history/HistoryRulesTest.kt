package io.github.dl4p1n.waypoint.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

/** History reads as the PC's does: its labels, dates, menu, search and empty lines. The Android app's HistoryRulesTest. */
class HistoryRulesTest {
  private val dec7 = LocalDateTime(2026, 12, 7, 18, 5)

  private fun row(action: String, title: String = "Water the plants", canReopen: Boolean = true, id: Long = 1) =
    HistoryRow(id, 10, action, title, dec7, canReopen)

  @Test
  fun details_say_what_happened_and_the_day() {
    assertEquals("Done Dec 7", row("Done").details)
    assertEquals("Canceled Dec 7", row("Canceled").details)
    assertEquals("Past Dec 7", row("Past").details)
    assertEquals("Reopened Dec 7", row("Reopened").details)
    assertEquals("Done Jan 3", HistoryRules.details("Done", LocalDateTime(2027, 1, 3, 9, 0)))
  }

  @Test
  fun only_a_reopened_row_is_not_struck_through() {
    assertTrue(row("Done").struck)
    assertTrue(row("Canceled").struck)
    assertTrue(row("Past").struck)
    assertFalse(row("Reopened").struck)
  }

  @Test
  fun the_title_follows_the_view() {
    assertEquals("History", HistoryRules.title(HistoryFilter.All))
    assertEquals("Done", HistoryRules.title(HistoryFilter.Done))
    assertEquals("Canceled", HistoryRules.title(HistoryFilter.Canceled))
    assertEquals("Reopened", HistoryRules.title(HistoryFilter.Reopened))
    assertEquals("Past", HistoryRules.title(HistoryFilter.Past))
    assertEquals(listOf("All", "Done", "Canceled", "Reopened", "Past"), HistoryFilter.entries.map { it.label })
  }

  @Test
  fun a_saved_view_comes_back_and_anything_else_is_all() {
    assertEquals(HistoryFilter.Past, HistoryFilter.find("Past"))
    assertEquals(HistoryFilter.All, HistoryFilter.find(null))
    assertEquals(HistoryFilter.All, HistoryFilter.find("Completed"))
  }

  @Test
  fun the_menu_offers_reopen_only_when_the_row_can_go_back() {
    assertEquals(listOf("Reopen", "Copy title", "Delete"), HistoryRules.menu(row("Done")))
    assertEquals(listOf("Copy title", "Delete"), HistoryRules.menu(row("Done", canReopen = false)))
  }

  @Test
  fun names_say_whose_box_and_menu_they_are() {
    assertEquals("Put Water the plants back on the list", HistoryRules.reopenName("Water the plants"))
    assertEquals("More for Water the plants, Done Dec 7", HistoryRules.menuName(row("Done")))
  }

  @Test
  fun search_matches_words_in_any_case_and_keeps_the_order() {
    val rows = listOf(row("Done", "Pay the phone bill", id = 1), row("Done", "Water the plants", id = 2), row("Past", "Phone the dentist", id = 3))
    assertEquals(listOf(1L, 3L), HistoryRules.shown(rows, "  PHONE ").map { it.id })
    assertEquals(listOf(1L, 2L, 3L), HistoryRules.shown(rows, "").map { it.id })
    assertEquals(emptyList<Long>(), HistoryRules.shown(rows, "laundry").map { it.id })
  }

  @Test
  fun at_most_a_hundred_rows_show() {
    val rows = (1L..150L).map { row("Done", "Task $it", id = it) }
    assertEquals(100, HistoryRules.shown(rows, "").size)
    assertEquals(1L, HistoryRules.shown(rows, "").first().id)
  }

  @Test
  fun empty_views_say_what_would_show_up_there() {
    assertEquals("Nothing here yet. Things you finish or cancel show up here.", HistoryRules.emptyText(HistoryFilter.All, ""))
    assertEquals("Things you finish show up here.", HistoryRules.emptyText(HistoryFilter.Done, " "))
    assertEquals("Things you cancel show up here.", HistoryRules.emptyText(HistoryFilter.Canceled, ""))
    assertEquals("Things you put back on To do show up here.", HistoryRules.emptyText(HistoryFilter.Reopened, ""))
    assertEquals("Events that went by without being checked off show up here.", HistoryRules.emptyText(HistoryFilter.Past, ""))
    assertEquals(
      "Nothing in History matches \"laundry\". Open things are on To do.",
      HistoryRules.emptyText(HistoryFilter.Done, " laundry "),
    )
  }
}
