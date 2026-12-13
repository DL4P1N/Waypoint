package io.github.dl4p1n.waypoint.data.suggest

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import io.github.dl4p1n.waypoint.data.Synced

/**
 * How a startable reminder was answered, the PC's reminder_answers: Start or Not now, and when. It syncs, so the PC
 * and the phone learn the same hard times of day. [itemId] is the item it was about.
 */
@Entity(tableName = "reminder_answers", indices = [Index(value = ["uid"], unique = true), Index("item_id")])
data class ReminderAnswerEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "answered_at") val answeredAt: String,
  @ColumnInfo(name = "item_id") val itemId: Long?,
  val answer: String,
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced

/** One finished session, with the kind of the item it was on, for what the suggestion learns. */
data class SittingRow(
  @ColumnInfo(name = "step_id") val stepId: Long?,
  @ColumnInfo(name = "started_at") val startedAt: String,
  @ColumnInfo(name = "begun_at") val begunAt: String?,
  @ColumnInfo(name = "ended_at") val endedAt: String,
  val kind: String,
)

/** One item checked off on time or later, for what the suggestion learns. */
data class FinishRow(val kind: String, @ColumnInfo(name = "due_date") val dueDate: String, @ColumnInfo(name = "happened_at") val happenedAt: String)

@Dao
interface SuggestionDao {
  @Insert suspend fun answer(answer: ReminderAnswerEntity): Long

  @Query("SELECT * FROM reminder_answers WHERE answered_at > :since") suspend fun answersSince(since: String): List<ReminderAnswerEntity>

  /** Finished sessions since then, with their item's kind. A session whose item is gone has nothing to learn from. */
  @Query(
    """
    SELECT s.step_id, s.started_at, s.begun_at, s.ended_at, i.kind FROM activation_sessions s JOIN items i ON i.id = s.item_id
    WHERE s.status = :finished AND s.ended_at IS NOT NULL AND s.ended_at > :since AND s.went_stale = 0
    """
  )
  // "Finished" is SessionStatus.Finished's name, as the app stores it.
  suspend fun sittingsSince(since: String, finished: String = "Finished"): List<SittingRow>

  /** Items checked off since then that had a due date, as History keeps them. */
  @Query(
    """
    SELECT kind, due_date, happened_at FROM item_history
    WHERE action = 'Done' AND hidden = 0 AND due_date IS NOT NULL AND happened_at > :since
      AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
    """
  )
  suspend fun finishesSince(since: String): List<FinishRow>
}
