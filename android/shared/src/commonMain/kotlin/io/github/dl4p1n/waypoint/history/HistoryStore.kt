package io.github.dl4p1n.waypoint.history

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.HistoryPageRow
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.todo.DeletedTodo
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * What the History page reads and changes on the shared database, as the Android app's HistoryRepository does.
 * Putting a row back and deleting one go through To do's own changes ([TodoStore]), so they work exactly as they do
 * there, Undo included.
 */
class HistoryStore(private val db: WaypointDatabase, private val todo: TodoStore) {
  private val page = db.historyPage()
  private val history = db.history()

  /** The rows for [filter] that hold [words], newest first, up to the PC's 100. */
  fun observe(filter: HistoryFilter, words: String = ""): Flow<List<HistoryRow>> =
    page.observe(filter.action).map { rows -> HistoryRules.shown(rows.map(HistoryPageRow::toRow), words) }

  /** Unchecking a row: the item is back on To do, as it was before that close. */
  suspend fun reopen(row: HistoryRow): Boolean = row.canReopen && todo.reopen(row.itemId, close = row.id) != null

  /**
   * Takes the item out of History, and off the list if it's still there, as the PC does. Undo ([undoDelete]) puts both
   * back. An item that's gone only has its History hidden.
   */
  suspend fun delete(row: HistoryRow): DeletedTodo? {
    if (todo.find(row.itemId) != null) return todo.delete(row.itemId)
    val hidden = db.useWriterConnection { it.immediateTransaction { history.shownFor(row.itemId).also { ids -> if (ids.isNotEmpty()) history.setHidden(ids, true) } } }
    val gone = ItemEntity(id = row.itemId, kind = ItemKind.Task.name, title = row.title, done = true)
    return DeletedTodo(gone, wasOpen = false, wasFinished = false, hiddenHistory = hidden)
  }

  suspend fun undoDelete(deleted: DeletedTodo) = todo.undoDelete(deleted)
}
