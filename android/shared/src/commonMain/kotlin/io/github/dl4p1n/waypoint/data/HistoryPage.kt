package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A History entry with whether it can be put back, worked out in the same read. */
data class HistoryPageRow(@Embedded val entry: HistoryEntity, @ColumnInfo(name = "can_reopen") val canReopen: Boolean)

@Dao
interface HistoryPageDao {
  /**
   * The History page's rows, newest first, from the PC's SearchHistory. Reopened shows the reopen rows themselves;
   * every other view shows closes still in force (not hidden, and not since undone), narrowed by what happened when
   * [action] isn't "". A row can be put back, as on the PC, when it's its item's latest close in force and the item
   * is still there and still closed, or moved on to its next date. Latest is worked out as [HistoryDao.latestClose] does.
   */
  @Query(
    """
    SELECT h.*,
      (i.id IS NOT NULL AND (i.done = 1 OR h.next_due_date IS NOT NULL)
        AND h.id = (SELECT x.id FROM item_history x
                    WHERE x.item_id = h.item_id AND x.action IN ('Done', 'Past', 'Canceled') AND x.hidden = 0
                      AND x.id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
                    ORDER BY CASE WHEN x.next_due_date IS NULL AND COALESCE((SELECT d.done FROM items d WHERE d.id = x.item_id), 0) <> 0 THEN 0 ELSE 1 END,
                      COALESCE(x.usual_date, x.due_date) DESC, x.happened_at DESC, x.uid DESC, x.id DESC LIMIT 1)) AS can_reopen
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
