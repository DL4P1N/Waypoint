package io.github.dl4p1n.waypoint.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
  /**
   * Open items, and done ones recent enough that they might still show crossed out. The exact rule needs today's
   * date, so it's applied after reading (see ItemGroups.visible). Shopping items are the Lists page's, as on the PC.
   */
  @Query(
    """
    SELECT * FROM items
    WHERE canceled = 0 AND kind <> 'Shopping' AND (done = 0 OR due_date >= :sinceDate OR done_at >= :sinceMoment)
    ORDER BY id
    """
  )
  fun observeList(sinceDate: String, sinceMoment: String): Flow<List<ItemEntity>>

  @Query("SELECT * FROM items WHERE id = :id") suspend fun find(id: Long): ItemEntity?

  @Query("SELECT * FROM items WHERE id = :id") fun observe(id: Long): Flow<ItemEntity?>

  @Insert suspend fun insert(item: ItemEntity): Long

  @Update suspend fun update(item: ItemEntity)

  @Query("UPDATE items SET done = 1, done_at = :now WHERE done = 0 AND parent_item_id = :parentId")
  suspend fun closeSteps(parentId: Long, now: String)

  /**
   * Open repeating items with an early "Remind me" and no reminder left to go off, which nothing else moves on
   * (TodoStore.moveOnMissed). Doses have their own rule, and one that keeps reminding always has its next reminder.
   */
  @Query(
    """
    SELECT * FROM items
    WHERE done = 0 AND canceled = 0 AND recurrence IS NOT NULL AND dose = 0 AND remind_before > 0 AND repeat_minutes IS NULL
      AND due_date IS NOT NULL AND NOT EXISTS (SELECT 1 FROM reminders r WHERE r.item_id = items.id)
    ORDER BY due_date, id
    """
  )
  suspend fun remindedEarly(): List<ItemEntity>
}

@Dao
interface ReminderDao {
  @Query("SELECT * FROM reminders WHERE item_id = :itemId ORDER BY remind_at, id")
  suspend fun forItem(itemId: Long): List<ReminderEntity>

  @Query("SELECT * FROM reminders WHERE id = :id") suspend fun find(id: Long): ReminderEntity?

  @Insert suspend fun insert(reminder: ReminderEntity): Long

  @Insert suspend fun insertAll(reminders: List<ReminderEntity>)

  @Query("UPDATE reminders SET remind_at = :at WHERE id = :id") suspend fun move(id: Long, at: String)

  /** Moves a reminder and makes it the one follow-up, as Not now on a plain reminder does. */
  @Query("UPDATE reminders SET remind_at = :at, follow_up = 1 WHERE id = :id") suspend fun moveAsFollowUp(id: Long, at: String)

  @Query("DELETE FROM reminders WHERE id = :id") suspend fun delete(id: Long)

  @Query("DELETE FROM reminders WHERE item_id = :itemId") suspend fun deleteForItem(itemId: Long)

  /** Stops an item's reminders, and its steps' too, since they count as its reminders. */
  @Query("DELETE FROM reminders WHERE item_id = :itemId OR item_id IN (SELECT id FROM items WHERE parent_item_id = :itemId)")
  suspend fun stopForItem(itemId: Long)

  /** Clears what came due while an item was closed, so reopening doesn't fire a backlog. A Reminder's missed one still fires. */
  @Query(
    """
    DELETE FROM reminders WHERE item_id = :itemId AND remind_at <= :now
      AND (SELECT kind <> 'Reminder' AND repeat_minutes IS NULL FROM items WHERE id = :itemId)
    """
  )
  suspend fun dropMissed(itemId: Long, now: String)

  /** Reminders due by now for items that are still open, oldest first. */
  @Query(
    """
    SELECT r.* FROM reminders r JOIN items i ON i.id = r.item_id
    WHERE i.done = 0 AND i.canceled = 0 AND r.remind_at <= :now
    ORDER BY r.remind_at, r.id
    """
  )
  suspend fun due(now: String): List<ReminderEntity>

  /** Every reminder of items that are still open, soonest first, for a phone that sets its notifications ahead (the iPhone). */
  @Query(
    """
    SELECT r.* FROM reminders r JOIN items i ON i.id = r.item_id
    WHERE i.done = 0 AND i.canceled = 0
    ORDER BY r.remind_at, r.id
    """
  )
  suspend fun open(): List<ReminderEntity>

  /** When the next reminder is due, for the alarm. */
  @Query(
    """
    SELECT MIN(r.remind_at) FROM reminders r JOIN items i ON i.id = r.item_id
    WHERE i.done = 0 AND i.canceled = 0
    """
  )
  suspend fun next(): String?

  /** The next one strictly after [now], leaving out those already due, for a phone that's holding them. */
  @Query(
    """
    SELECT MIN(r.remind_at) FROM reminders r JOIN items i ON i.id = r.item_id
    WHERE i.done = 0 AND i.canceled = 0 AND r.remind_at > :now
    """
  )
  suspend fun nextAfter(now: String): String?
}

@Dao
interface HistoryDao {
  @Insert suspend fun insert(entry: HistoryEntity): Long

  @Query("SELECT * FROM item_history WHERE item_id = :itemId ORDER BY id")
  suspend fun forItem(itemId: Long): List<HistoryEntity>

  /**
   * The item's latest close that's still standing: not hidden, and not since undone by a reopen. Latest is by the day
   * the close was for (a moved one counts as its usual day), then by when it was recorded, then by uid, as the PC's
   * LatestCloseFirst and [HistoryPageDao.observe] have it. The id can't say: rows that came by sync are numbered in
   * the order they were written. One thing comes before the day: while the item is finished now, a close with no next
   * date is the one that finished it, whatever day it was for (its repeat or date may since have been taken off, or
   * the occurrence moved earlier). Only while it's finished, since rows older than next_due_date have none either.
   */
  @Query(
    """
    SELECT * FROM item_history
    WHERE item_id = :itemId AND action IN ('Done', 'Past', 'Canceled') AND hidden = 0
      AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
    ORDER BY CASE WHEN next_due_date IS NULL AND COALESCE((SELECT i.done FROM items i WHERE i.id = :itemId), 0) <> 0 THEN 0 ELSE 1 END,
      COALESCE(usual_date, due_date) DESC, happened_at DESC, uid DESC, id DESC LIMIT 1
    """
  )
  suspend fun latestClose(itemId: Long): HistoryEntity?

  /**
   * The Past entry a repeating item's notification was about, so its Done can be kept as Done. It's the day's Past
   * that still stands: one since undone isn't it, and the id can't say which is newer after a sync.
   */
  @Query(
    """
    SELECT * FROM item_history
    WHERE item_id = :itemId AND action = 'Past' AND due_date = :dueDate
      AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
    ORDER BY happened_at DESC, uid DESC, id DESC LIMIT 1
    """
  )
  suspend fun latestPast(itemId: Long, dueDate: String): HistoryEntity?

  /**
   * How a repeating item's day ended, when anything says: its Done or Past that still stands, the newest when a sync
   * left more than one. Null for a day the item was never closed on.
   */
  @Query(
    """
    SELECT * FROM item_history
    WHERE item_id = :itemId AND action IN ('Done', 'Past') AND due_date = :dueDate
      AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
    ORDER BY happened_at DESC, uid DESC, id DESC LIMIT 1
    """
  )
  suspend fun closeOf(itemId: Long, dueDate: String): HistoryEntity?

  @Query("UPDATE item_history SET action = :action, happened_at = :at WHERE id = :id")
  suspend fun setAction(id: Long, action: String, at: String)

  @Query("SELECT id FROM item_history WHERE hidden = 0 AND (item_id = :itemId OR item_id IN (SELECT id FROM items WHERE parent_item_id = :itemId))")
  suspend fun shownFor(itemId: Long): List<Long>

  @Query("UPDATE item_history SET hidden = :hidden WHERE id IN (:ids)")
  suspend fun setHidden(ids: List<Long>, hidden: Boolean)
}
