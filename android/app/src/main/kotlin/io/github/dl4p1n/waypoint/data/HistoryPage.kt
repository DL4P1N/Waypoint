package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.HistoryFilter
import io.github.dl4p1n.waypoint.core.HistoryRow
import io.github.dl4p1n.waypoint.core.HistoryRules
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A History entry with whether it can be put back, worked out in the same read. */
data class HistoryPageRow(@Embedded val entry: HistoryEntity, @ColumnInfo(name = "can_reopen") val canReopen: Boolean) {
  fun toRow() =
    HistoryRow(entry.id, entry.itemId, entry.action, entry.title, Formats.readMoment(entry.happenedAt)!!, canReopen)
}

@Dao
interface HistoryPageDao {
  /**
   * The History page's rows, newest first, from the PC's SearchHistory. Reopened shows the reopen rows themselves;
   * every other view shows closes still in force (not hidden, and not since undone), narrowed by what happened when
   * [action] isn't "". A row can be put back, as on the PC, when it's its item's latest close in force and the item
   * is still there and still closed, or moved on to its next date.
   */
  @Query(
    """
    SELECT h.*,
      (i.id IS NOT NULL AND (i.done = 1 OR h.next_due_date IS NOT NULL)
        AND h.id = (SELECT MAX(x.id) FROM item_history x
                    WHERE x.item_id = h.item_id AND x.action IN ('Done', 'Past', 'Canceled') AND x.hidden = 0
                      AND x.id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL))) AS can_reopen
    FROM item_history h LEFT JOIN items i ON i.id = h.item_id
    WHERE h.hidden = 0 AND (
      (:action = 'Reopened' AND h.action = 'Reopened')
      OR (:action <> 'Reopened' AND h.action <> 'Reopened' AND (:action = '' OR h.action = :action)
          AND h.id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)))
    ORDER BY h.happened_at DESC, h.id DESC
    """
  )
  fun observe(action: String): Flow<List<HistoryPageRow>>
}

/**
 * What the History page reads and changes. Putting a row back and deleting one go through To do's own changes, so
 * they work exactly as they do there, Undo included.
 */
class HistoryRepository(private val db: WaypointDatabase, private val todo: TodoRepository) {
  private val page = db.historyPage()
  private val history = db.history()

  /** The rows for [filter] that hold [words], up to the PC's 100. */
  fun observe(filter: HistoryFilter, words: String): Flow<List<HistoryRow>> =
    page.observe(filter.action).map { rows -> HistoryRules.shown(rows.map(HistoryPageRow::toRow), words) }

  /** Unchecking a row: the item is back on To do, as it was before that close. */
  suspend fun reopen(row: HistoryRow): Boolean = row.canReopen && todo.reopen(row.itemId)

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
