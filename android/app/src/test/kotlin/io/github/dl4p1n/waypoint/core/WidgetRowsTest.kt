package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home-screen widget lists To do's Up next as the page does, as headings and rows. */
class WidgetRowsTest {
  private val today = LocalDate.of(2026, 12, 9)

  private fun lines(items: List<Item>, hideDone: Boolean = false) =
    WidgetRows.lines(items, today, hideDone).map {
      when (it) {
        is WidgetLine.Heading -> "# ${it.label}"
        is WidgetLine.Row -> it.item.title + if (it.item.done) " (done)" else ""
      }
    }

  @Test
  fun rows_come_in_to_dos_order_under_its_day_headings() {
    val items =
      listOf(
        Item(1, ItemKind.Task, "Made-up errand", today.plusDays(1)),
        Item(2, ItemKind.Deadline, "Made-up form", today),
        Item(3, ItemKind.Event, "Made-up party", today, LocalTime.of(18, 0)),
        Item(4, ItemKind.Task, "Someday chore"),
        Item(5, ItemKind.Task, "Left from last week", today.minusDays(5)),
        Item(6, ItemKind.Task, "A step", today, parentItemId = 2),
        Item(7, ItemKind.Shopping, "Made-up milk"),
      )
    assertEquals(
      listOf("# Overdue", "Left from last week", "# Today", "Made-up party", "Made-up form", "# Tomorrow", "Made-up errand", "# No date", "Someday chore"),
      lines(items),
    )
  }

  @Test
  fun a_done_row_stays_crossed_out_unless_hide_done_is_on() {
    val done = Item(1, ItemKind.Task, "Made-up errand", today, done = true, doneAt = LocalDateTime.of(2026, 12, 9, 9, 0))
    val open = Item(2, ItemKind.Task, "Made-up chore", today)
    assertEquals(listOf("# Today", "Made-up chore", "Made-up errand (done)"), lines(listOf(done, open)))
    assertEquals(listOf("# Today", "Made-up chore"), lines(listOf(done, open), hideDone = true))
    val row = WidgetRows.lines(listOf(done), today, false).filterIsInstance<WidgetLine.Row>().single()
    assertNull(row.mark)
    assertEquals("Made-up errand, done. Mark not done", WidgetRows.boxLabel(done))
    assertEquals("Mark Made-up chore done", WidgetRows.boxLabel(open))
  }

  @Test
  fun rows_carry_their_mark_and_detail() {
    val row = WidgetRows.lines(listOf(Item(3, ItemKind.Event, "Made-up party", today, LocalTime.of(18, 0))), today, false).filterIsInstance<WidgetLine.Row>().single()
    assertEquals("Event  ·  6:00 PM", row.detail)
    assertEquals(ItemMark.Personal, row.mark)
    assertEquals(ItemMark.Urgent, WidgetRows.lines(listOf(Item(2, ItemKind.Deadline, "Made-up form", today)), today, false).filterIsInstance<WidgetLine.Row>().single().mark)
  }

  @Test
  fun the_widget_holds_at_most_forty_rows_and_nothing_says_how_to_add() {
    val many = (1L..60L).map { Item(it, ItemKind.Task, "Made-up chore $it", today) }
    assertEquals(WidgetRows.MAX_ROWS, WidgetRows.lines(many, today, false).count { it is WidgetLine.Row })
    assertTrue(WidgetRows.lines(emptyList(), today, false).isEmpty())
  }
}
