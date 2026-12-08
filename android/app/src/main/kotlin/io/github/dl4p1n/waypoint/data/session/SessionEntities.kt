package io.github.dl4p1n.waypoint.data.session

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.data.Synced
import kotlinx.coroutines.flow.Flow

/*
 * Both tables follow the sync rules in Sync (see android/CONTRIBUTING-android.md): the database fills in uid and
 * changed_at, and a delete leaves a tombstone. Column names follow the PC's activation_sessions and handoffs tables.
 * Moments are local "yyyy-MM-ddTHH:mm:ss", as everywhere else.
 */

/** A Start session, the PC's activation_sessions. Queue is a JSON array of the actions after this one. */
@Entity(tableName = "activation_sessions", indices = [Index(value = ["uid"], unique = true), Index("item_id"), Index("status")])
data class SessionEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  @ColumnInfo(name = "item_id") val itemId: Long?,
  @ColumnInfo(name = "task_title") val taskTitle: String,
  val action: String,
  val status: String,
  @ColumnInfo(name = "started_at") val startedAt: String,
  @ColumnInfo(name = "begun_at") val begunAt: String?,
  @ColumnInfo(name = "ended_at") val endedAt: String?,
  @ColumnInfo(name = "stopping_note") val stoppingNote: String?,
  val resource: String?,
  val method: String,
  @ColumnInfo(name = "step_id") val stepId: Long?,
  val queue: String,
  @ColumnInfo(name = "prompt_at") val promptAt: String?,
  @ColumnInfo(name = "prompt_kind") val promptKind: String?,
  @ColumnInfo(name = "smaller_count") val smallerCount: Int,
  @ColumnInfo(name = "touched_at") val touchedAt: String?,
  @ColumnInfo(name = "went_stale") val wentStale: Boolean,
  /** Lasting id for sync. Leave it "" and the database makes one and keeps it; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toSession() =
    Session(
      id = id,
      itemId = itemId,
      taskTitle = taskTitle,
      action = action,
      status = SessionStatus.valueOf(status),
      startedAt = Formats.readMoment(startedAt)!!,
      begunAt = Formats.readMoment(begunAt),
      endedAt = Formats.readMoment(endedAt),
      stoppingNote = stoppingNote,
      resource = resource,
      method = method,
      stepId = stepId,
      queue = JsonStrings.read(queue),
      promptAt = Formats.readMoment(promptAt),
      promptKind = promptKind,
      smallerCount = smallerCount,
      touchedAt = Formats.readMoment(touchedAt),
      wentStale = wentStale,
    )

  companion object {
    fun of(session: Session) =
      SessionEntity(
        id = session.id,
        itemId = session.itemId,
        taskTitle = session.taskTitle,
        action = session.action,
        status = session.status.name,
        startedAt = Formats.storeMoment(session.startedAt)!!,
        begunAt = Formats.storeMoment(session.begunAt),
        endedAt = Formats.storeMoment(session.endedAt),
        stoppingNote = session.stoppingNote,
        resource = session.resource,
        method = session.method,
        stepId = session.stepId,
        queue = JsonStrings.write(session.queue),
        promptAt = Formats.storeMoment(session.promptAt),
        promptKind = session.promptKind,
        smallerCount = session.smallerCount,
        touchedAt = Formats.storeMoment(session.touchedAt),
        wentStale = session.wentStale,
      )
  }
}

/**
 * A saved spot from Save my spot, the PC's handoffs table. Links and thoughts are JSON arrays. Notes can list these
 * with [SavedSpotDao.observeAll].
 */
@Entity(tableName = "handoffs", indices = [Index(value = ["uid"], unique = true)])
data class SavedSpotEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val project: String,
  val stopped: String?,
  val next: String?,
  val links: String,
  val thoughts: String,
  @ColumnInfo(name = "created_at") val createdAt: String,
  /** Lasting id for sync. Leave it "" and the database makes one and keeps it; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  fun toSpot() =
    SavedSpot(id, project, stopped, next, JsonStrings.read(links), JsonStrings.read(thoughts), Formats.readMoment(createdAt)!!)
}

@Dao
interface SessionDao {
  @Query("SELECT * FROM activation_sessions WHERE status = :status ORDER BY id DESC LIMIT 1")
  suspend fun newest(status: String): SessionEntity?

  @Query("SELECT * FROM activation_sessions WHERE status = 'Paused' AND item_id = :itemId ORDER BY id DESC LIMIT 1")
  suspend fun pausedFor(itemId: Long): SessionEntity?

  @Query("SELECT * FROM activation_sessions WHERE id = :id") suspend fun find(id: Long): SessionEntity?

  @Query("SELECT * FROM activation_sessions ORDER BY id") suspend fun all(): List<SessionEntity>

  /** Whether a session on this item was started or touched since then, so it was being worked on. */
  @Query(
    """
    SELECT COUNT(*) > 0 FROM activation_sessions
    WHERE item_id = :itemId AND (started_at >= :since OR touched_at >= :since)
    """
  )
  suspend fun workedOnSince(itemId: Long, since: String): Boolean

  /** When the next trial check-in is due, for the alarm. */
  @Query("SELECT MIN(prompt_at) FROM activation_sessions WHERE prompt_at IS NOT NULL AND status IN ('Active', 'Paused')")
  suspend fun nextPrompt(): String?

  @Query("SELECT * FROM activation_sessions WHERE status = 'Active' ORDER BY id DESC LIMIT 1")
  fun observeActive(): Flow<SessionEntity?>

  /** An item's open steps, in the order they were added, read here so the To do DAOs stay as they are. */
  @Query("SELECT * FROM items WHERE parent_item_id = :parentId AND done = 0 AND canceled = 0 ORDER BY id")
  suspend fun openSteps(parentId: Long): List<io.github.dl4p1n.waypoint.data.ItemEntity>

  @Insert suspend fun insert(session: SessionEntity): Long

  @Update suspend fun update(session: SessionEntity)
}

@Dao
interface SavedSpotDao {
  @Query("SELECT * FROM handoffs ORDER BY id DESC") suspend fun newestFirst(): List<SavedSpotEntity>

  /** Every saved spot, newest first, for a list in Notes. */
  @Query("SELECT * FROM handoffs ORDER BY id DESC") fun observeAll(): Flow<List<SavedSpotEntity>>

  @Query("SELECT MAX(created_at) FROM handoffs") suspend fun lastSaved(): String?

  /** The newest spot saved since then with no next step, still waiting for one. */
  @Query("SELECT * FROM handoffs WHERE next IS NULL AND created_at >= :since ORDER BY id DESC LIMIT 1")
  suspend fun waitingForNext(since: String): SavedSpotEntity?

  @Query("UPDATE handoffs SET next = :next WHERE id = :id") suspend fun setNext(id: Long, next: String)

  @Insert suspend fun insert(spot: SavedSpotEntity): Long

  /** Deletes a saved spot. The database leaves a tombstone for sync. */
  @Query("DELETE FROM handoffs WHERE id = :id") suspend fun delete(id: Long)
}
