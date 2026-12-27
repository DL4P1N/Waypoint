package io.github.dl4p1n.waypoint.core

import java.time.LocalDate

/** One line of the home-screen widget: a day's heading, or a row with its box. */
sealed interface WidgetLine {
  data class Heading(val label: String) : WidgetLine

  /** [mark] is what the bar beside it means, or null once it's done. [detail] is the line under the title. */
  data class Row(val item: Item, val detail: String, val mark: ItemMark?, val spoken: String) : WidgetLine
}

/**
 * What the home-screen widget lists: To do's Up next, as the page shows it with no filter or search, in the same
 * order and under the same day headings. Steps stay inside the app, so each row is one thing to check off. Done rows
 * stay crossed out, as on the page, unless Hide done is on, so a box checked by mistake can be unchecked.
 *
 * The calendars' events are among the rows as To do has them (calendar.CalendarTodo): a deadline, an exam within two
 * weeks, an appointment or event today and tomorrow, each once. One that shows as a typed item is that item's row, and
 * a class or a shift is never a row.
 */
object WidgetRows {
  const val TITLE = TodoPageWords.UP_NEXT

  /** The most rows the widget holds. The rest are in the app. */
  const val MAX_ROWS = 40

  const val EMPTY = "Nothing on To do yet. Press + to add something."
  const val ADD = "Add to To do"
  const val OPEN = "Open To do"

  /** [events] are the calendar's rows on [today], as core.calendar.CalendarTodo.rows gives them. */
  fun lines(items: List<Item>, today: LocalDate, hideDone: Boolean, events: List<Item> = emptyList()): List<WidgetLine> {
    val tops = ItemGroups.visible(items + events, today, hideDone).filter { it.parentItemId == null && it.kind != ItemKind.Shopping }
    val lines = mutableListOf<WidgetLine>()
    var rows = 0
    for (group in ItemGroups.byDay(tops, today)) {
      if (rows >= MAX_ROWS) break
      lines += WidgetLine.Heading(group.label)
      for (row in group.rows) {
        if (rows >= MAX_ROWS) break
        val item = row.item
        lines += WidgetLine.Row(item, ItemGroups.rowDetail(item), if (item.done) null else ItemMarks.of(item, today), ItemGroups.spokenName(item, today))
        rows++
      }
    }
    return lines
  }

  /** What TalkBack says for a row's box: what tapping it does. */
  fun boxLabel(item: Item): String = if (item.done) "${item.title}, done. Mark not done" else "Mark ${item.title} done"
}
