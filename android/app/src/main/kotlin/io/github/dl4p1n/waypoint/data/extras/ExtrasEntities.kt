package io.github.dl4p1n.waypoint.data.extras

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import io.github.dl4p1n.waypoint.core.DoseTaken
import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Waiting
import io.github.dl4p1n.waypoint.data.Synced
import kotlinx.coroutines.flow.Flow

/*
 * Doses, Waiting on and "This didn't help", with the PC's table and column names, so they sync as the PC keeps them
 * (sync/schema.json). Each has the uid and changed_at every synced table has; see data/Sync.
 */

/** One Took it: the dose (items.id), the day of the reminder it answered, and when. Kept once per day, for 30 days. */
@Entity(tableName = "dose_taken", indices = [Index(value = ["item_id", "due_on"], unique = true), Index(value = ["uid"], unique = true)])
data class DoseTakenEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "item_id") val itemId: Long,
  @ColumnInfo(name = "due_on") val dueOn: String,
  @ColumnInfo(name = "taken_at") val takenAt: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toTaken() = DoseTaken(Formats.readDate(dueOn)!!, Formats.readMoment(takenAt)!!)
}

/**
 * The wait beside an item that's waiting on someone (items.id, one each), as the PC keeps it. Its one nudge is an
 * ordinary reminder of the item. replied_at and the reply's sender and subject only ever come from the PC, which
 * reads email; the phone doesn't.
 */
@Entity(tableName = "waiting_on", indices = [Index(value = ["item_id"], unique = true), Index(value = ["uid"], unique = true)])
data class WaitingOnEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "item_id") val itemId: Long,
  val who: String,
  val topic: String? = null,
  val since: String,
  @ColumnInfo(name = "follow_up_on") val followUpOn: String,
  val email: String? = null,
  @ColumnInfo(name = "replied_at") val repliedAt: String? = null,
  @ColumnInfo(name = "reply_from") val replyFrom: String? = null,
  @ColumnInfo(name = "reply_subject") val replySubject: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toWaiting(title: String) =
    Waiting(
      itemId = itemId,
      title = title,
      who = who,
      topic = topic,
      since = Formats.readMoment(since)!!,
      followUpOn = Formats.readDate(followUpOn)!!,
      email = email,
      repliedAt = Formats.readMoment(repliedAt),
      replyFrom = replyFrom,
      replySubject = replySubject,
    )
}

/** One "This didn't help". item_id is the To do item it was about, if any; its title is kept beside it, so it still reads after the item is gone. */
@Entity(tableName = "feedback", indices = [Index(value = ["uid"], unique = true)])
data class FeedbackEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val at: String,
  val feature: String,
  @ColumnInfo(name = "item_id") val itemId: Long? = null,
  @ColumnInfo(name = "item_title") val itemTitle: String? = null,
  val note: String? = null,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toEntry() = FeedbackEntry(id, Formats.readMoment(at)!!, feature, itemTitle, note)
}

/** A waiting row with its item's title, as To do and the cards read it. */
data class WaitingRow(
  @androidx.room.Embedded val wait: WaitingOnEntity,
  val title: String,
) {
  fun toWaiting() = wait.toWaiting(title)
}

@Dao
interface DoseDao {
  @Insert suspend fun insert(taken: DoseTakenEntity): Long

  @Query("SELECT * FROM dose_taken WHERE item_id = :itemId AND due_on = :dueOn") suspend fun on(itemId: Long, dueOn: String): DoseTakenEntity?

  /** Newest first. */
  @Query("SELECT * FROM dose_taken WHERE item_id = :itemId ORDER BY taken_at DESC") suspend fun forItem(itemId: Long): List<DoseTakenEntity>

  @Query("DELETE FROM dose_taken WHERE item_id = :itemId AND due_on = :dueOn") suspend fun forget(itemId: Long, dueOn: String)

  /** Only about a month is kept, enough to answer "did I take it?". */
  @Query("DELETE FROM dose_taken WHERE taken_at < :cutoff") suspend fun prune(cutoff: String)

  /** Every dose still kept, as items rows. */
  @Query("SELECT * FROM items WHERE dose = 1 AND canceled = 0 AND recurrence IS NOT NULL ORDER BY id")
  suspend fun doses(): List<io.github.dl4p1n.waypoint.data.ItemEntity>

  /** Open doses whose day is over, to move on. */
  @Query("SELECT * FROM items WHERE dose = 1 AND done = 0 AND canceled = 0 AND recurrence IS NOT NULL AND due_date < :today")
  suspend fun past(today: String): List<io.github.dl4p1n.waypoint.data.ItemEntity>

  /** Whether an open dose is on today or earlier, so the alarm wakes when its day is over. */
  @Query("SELECT COUNT(*) > 0 FROM items WHERE dose = 1 AND done = 0 AND canceled = 0 AND recurrence IS NOT NULL AND due_date <= :today")
  suspend fun anyOpenThrough(today: String): Boolean

  @Query("UPDATE items SET dose = :dose, repeat_minutes = CASE WHEN :dose = 1 THEN NULL ELSE repeat_minutes END WHERE id = :id AND recurrence IS NOT NULL")
  suspend fun setDose(id: Long, dose: Boolean): Int
}

@Dao
interface WaitingDao {
  /** Every open item that's waiting, soonest follow-up first. Finished ones are left in the table for a reopen. */
  @Query(
    """
    SELECT w.*, i.title AS title FROM waiting_on w JOIN items i ON i.id = w.item_id
    WHERE i.done = 0 AND i.canceled = 0 ORDER BY w.follow_up_on, w.item_id
    """
  )
  fun observe(): Flow<List<WaitingRow>>

  @Query(
    """
    SELECT w.*, i.title AS title FROM waiting_on w JOIN items i ON i.id = w.item_id
    WHERE i.done = 0 AND i.canceled = 0 ORDER BY w.follow_up_on, w.item_id
    """
  )
  suspend fun open(): List<WaitingRow>

  @Query("SELECT * FROM waiting_on WHERE item_id = :itemId") suspend fun find(itemId: Long): WaitingOnEntity?

  @Insert suspend fun insert(wait: WaitingOnEntity): Long

  @androidx.room.Update suspend fun update(wait: WaitingOnEntity)

  @Query("DELETE FROM waiting_on WHERE item_id = :itemId") suspend fun delete(itemId: Long): Int
}

@Dao
interface FeedbackDao {
  @Insert suspend fun insert(entry: FeedbackEntity): Long

  @Query("UPDATE feedback SET note = :note WHERE id = :id") suspend fun note(id: Long, note: String?): Int

  /** Newest first. */
  @Query("SELECT * FROM feedback ORDER BY at DESC, id DESC") fun observe(): Flow<List<FeedbackEntity>>

  @Query("SELECT * FROM feedback ORDER BY at DESC, id DESC") suspend fun all(): List<FeedbackEntity>

  @Query("DELETE FROM feedback") suspend fun clear(): Int

  @Insert suspend fun restore(entries: List<FeedbackEntity>)
}
