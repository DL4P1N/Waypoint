package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.history.HistoryFilter
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryRules
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.history.toRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * What the History page reads and changes, with the shared rows and rules (history.HistoryRules). Putting a row back
 * and deleting one go through To do's own changes, so they work exactly as they do there, Undo included. That's the
 * app's TodoRepository, which rearms the reminder alarms, so this stays beside it rather than the shared HistoryStore.
 */
class HistoryRepository(private val db: WaypointDatabase, private val todo: TodoRepository) {
  private val page = db.historyPage()
  private val history = db.history()

  /** The rows for [filter] that hold [words], up to the PC's 100. */
  fun observe(filter: HistoryFilter, words: String): Flow<List<HistoryRow>> =
    page.observe(filter.action).map { rows -> HistoryRules.shown(rows.map(HistoryPageRow::toRow), words) }

  /** Unchecking a row: the item is back on To do, as it was before that close. */
  suspend fun reopen(row: HistoryRow): Boolean = row.canReopen && todo.reopen(row.itemId, close = row.id)

  /**
   * Takes the item out of History, and off the list if it's still there, as the PC does. Undo ([undoDelete]) puts both
   * back. An item that's gone only has its History hidden.
   */
  suspend fun delete(row: HistoryRow): DeletedItem? {
    if (todo.find(row.itemId) != null) return todo.delete(row.itemId)
    val hidden = history.shownFor(row.itemId)
    if (hidden.isNotEmpty()) history.setHidden(hidden, true)
    return DeletedItem(Item(row.itemId, ItemKind.Task, row.title, done = true), wasOpen = false, wasFinished = false, hiddenHistory = hidden)
  }

  suspend fun undoDelete(deleted: DeletedItem) = todo.undoDelete(deleted)
}
