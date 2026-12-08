package io.github.dl4p1n.waypoint.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * History's views, as in the PC's column. All is every close still in force; Reopened is what was put back on the
 * list. [action] is what item_history calls it ("" for All).
 */
enum class HistoryFilter(val label: String, val action: String) {
  All("All", ""),
  Done("Done", "Done"),
  Canceled("Canceled", "Canceled"),
  Reopened("Reopened", "Reopened"),
  Past("Past", "Past");

  companion object {
    fun find(name: String?): HistoryFilter = entries.firstOrNull { it.name == name } ?: All
  }
}

/** One History row: what happened to which item, and when. [canReopen] says whether its box can put it back. */
data class HistoryRow(
  val id: Long,
  val itemId: Long,
  val action: String,
  val title: String,
  val at: LocalDateTime,
  val canReopen: Boolean,
) {
  /** A reopened row isn't closed, so it isn't struck through. */
  val struck: Boolean get() = action != REOPENED

  /** "Done Dec 7", "Canceled Dec 6", "Past Dec 5", "Reopened Dec 4". */
  val details: String get() = HistoryRules.details(action, at)

  private companion object {
    const val REOPENED = "Reopened"
  }
}

/** The PC's History page rules and words (HistoryView.xaml.cs), so both read the same. */
object HistoryRules {
  /** The newest this many are shown, as on the PC. */
  const val SHOWN = 100

  const val TITLE = "History"
  const val SEARCH_HINT = "Search history"
  const val REOPEN = "Reopen"
  const val DELETE = "Delete"
  const val COPY_TITLE = "Copy title"
  const val BOX_HINT = "Uncheck to put it back on To do"

  private val day = DateTimeFormatter.ofPattern("MMM d", Locale.US)

  /** The page's title: History for All, and the view's own name for the rest. */
  fun title(filter: HistoryFilter): String = if (filter == HistoryFilter.All) TITLE else filter.label

  /** Done is the one word for finished, as on To do and in History's views. */
  fun label(action: String): String = if (action == "Done") "Done" else action

  fun details(action: String, at: LocalDateTime): String = "${label(action)} ${day.format(at)}"

  /** The box's name, so each one says which item it puts back. */
  fun reopenName(title: String): String = "Put $title back on the list"

  /** The ⋯ button's name, so each one says whose menu it opens and what the row is. */
  fun menuName(row: HistoryRow): String = "More for ${row.title}, ${row.details}"

  /** The row's menu, with the PC's items. Delete is last and set apart, as in every menu on the phone. */
  fun menu(row: HistoryRow): List<String> = listOfNotNull(REOPEN.takeIf { row.canReopen }, COPY_TITLE, DELETE)

  /** Whether the row's title holds what was typed, in any case. Nothing typed matches everything. */
  fun matches(title: String, words: String): Boolean = words.isBlank() || title.contains(words.trim(), ignoreCase = true)

  /** The rows to show for a search: those that match, newest first as they came, up to [SHOWN]. */
  fun shown(rows: List<HistoryRow>, words: String): List<HistoryRow> = rows.asSequence().filter { matches(it.title, words) }.take(SHOWN).toList()

  /** What an empty view says: what would show up there, or, for a search, where else the thing might be. */
  fun emptyText(filter: HistoryFilter, search: String): String {
    val words = search.trim()
    if (words.isNotEmpty()) return "Nothing in History matches \"$words\". Open things are on To do."
    return when (filter) {
      HistoryFilter.Done -> "Things you finish show up here."
      HistoryFilter.Canceled -> "Things you cancel show up here."
      HistoryFilter.Reopened -> "Things you put back on To do show up here."
      HistoryFilter.Past -> "Events that went by without being checked off show up here."
      HistoryFilter.All -> "Nothing here yet. Things you finish or cancel show up here."
    }
  }
}
