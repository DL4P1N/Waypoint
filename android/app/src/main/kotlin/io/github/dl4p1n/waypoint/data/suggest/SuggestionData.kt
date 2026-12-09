package io.github.dl4p1n.waypoint.data.suggest

import android.content.SharedPreferences
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.suggest.NextAction
import io.github.dl4p1n.waypoint.core.suggest.NotNowDeclines
import io.github.dl4p1n.waypoint.core.suggest.PastAnswer
import io.github.dl4p1n.waypoint.core.suggest.PastFinish
import io.github.dl4p1n.waypoint.core.suggest.PastSitting
import io.github.dl4p1n.waypoint.core.suggest.ReminderAnswer
import io.github.dl4p1n.waypoint.core.suggest.SuggestionHabits
import io.github.dl4p1n.waypoint.data.Synced
import java.time.Duration
import java.time.LocalDateTime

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
  suspend fun sittingsSince(since: String, finished: String = SessionStatus.Finished.name): List<SittingRow>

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

/**
 * The two short-lived lists the suggestion keeps, as the PC keeps them in its preferences: items turned down with Not
 * now for a snooze window ([NotNowDeclines]), and items passed on today with the card's Not now ([NextAction]). They
 * last minutes or a day, and the PC doesn't sync them either, so they stay on the phone.
 */
interface SuggestionMemory {
  fun read(key: String): String?

  fun write(key: String, value: String)

  /** An in-memory one, for tests and for a repository nobody gave a store. */
  class InMemory : SuggestionMemory {
    private val values = HashMap<String, String>()

    @Synchronized override fun read(key: String): String? = values[key]

    @Synchronized override fun write(key: String, value: String) {
      values[key] = value
    }
  }

  /** The app's own: the settings file, under the PC's preference names. */
  class Prefs(private val prefs: SharedPreferences) : SuggestionMemory {
    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String) = prefs.edit().putString(key, value).apply()
  }
}

/**
 * What the suggestion and the energy buttons remember: how reminders were answered, what was just declined and what
 * was passed on today, and what's learned from sessions and History. Each read and write is its own, as on the PC.
 */
class SuggestionStore(private val dao: SuggestionDao, private val memory: SuggestionMemory) {
  private val lock = Any()

  /** Not now on a card that offered Start, or Pause on a session: passed over for a snooze window. */
  fun decline(itemRef: String, now: LocalDateTime) {
    synchronized(lock) { memory.write(NotNowDeclines.PREFERENCE, NotNowDeclines.add(memory.read(NotNowDeclines.PREFERENCE), itemRef, now)) }
  }

  fun declined(now: LocalDateTime): Set<String> = NotNowDeclines.read(memory.read(NotNowDeclines.PREFERENCE), now)

  /** Not now on the suggestion card: passed on for the rest of today. */
  fun skip(itemRef: String, now: LocalDateTime) {
    synchronized(lock) { memory.write(NextAction.SKIPPED_PREFERENCE, NextAction.addSkipped(memory.read(NextAction.SKIPPED_PREFERENCE), now.toLocalDate(), itemRef)) }
  }

  fun skipped(now: LocalDateTime): Set<String> = NextAction.readSkipped(memory.read(NextAction.SKIPPED_PREFERENCE), now.toLocalDate())

  /**
   * Keeps how a reminder card was answered, only for one that offered Start, as the PC does. Not now also passes the
   * item over for a snooze window.
   */
  suspend fun answered(item: Item, answer: ReminderAnswer, now: LocalDateTime) {
    if (!offersStart(item)) return
    dao.answer(ReminderAnswerEntity(answeredAt = Formats.storeMoment(now)!!, itemId = item.id, answer = answer.name))
    if (answer == ReminderAnswer.NotNow) decline("item:${item.id}", now)
  }

  /** The suggestion's sizes and timing, learned from the last few months. Defaults fill in wherever there's too little. */
  suspend fun habits(now: LocalDateTime): SuggestionHabits {
    val since = Formats.storeMoment(now.minusDays(SuggestionHabits.LOOK_BACK_DAYS))!!
    val sittings =
      dao.sittingsSince(since).mapNotNull { row ->
        val began = Formats.readMoment(row.begunAt ?: row.startedAt) ?: return@mapNotNull null
        val ended = Formats.readMoment(row.endedAt) ?: return@mapNotNull null
        // A session that ran this long was set down and picked up later, so it isn't a real sitting.
        if (Duration.between(began, ended) > Activation.STALE_AFTER) return@mapNotNull null
        val kind = runCatching { ItemKind.valueOf(row.kind) }.getOrNull() ?: return@mapNotNull null
        PastSitting(kind, row.stepId != null, ended, Duration.between(began, ended).toMillis() / 60_000.0)
      }
    val finishes =
      dao.finishesSince(since).mapNotNull { row ->
        val kind = runCatching { ItemKind.valueOf(row.kind) }.getOrNull() ?: return@mapNotNull null
        PastFinish(kind, Formats.readDate(row.dueDate)!!, Formats.readMoment(row.happenedAt)!!.toLocalDate())
      }
    val answers = dao.answersSince(since).mapNotNull { row ->
      val answer = runCatching { ReminderAnswer.valueOf(row.answer) }.getOrNull() ?: return@mapNotNull null
      PastAnswer(Formats.readMoment(row.answeredAt)!!, answer)
    }
    return SuggestionHabits.learn(sittings, finishes, answers, now)
  }

  companion object {
    /** The PC's Activation.CardOffersStart: a task, deadline or exam that doesn't repeat. */
    fun offersStart(item: Item): Boolean =
      item.recurrence == null && (item.kind == ItemKind.Task || item.kind == ItemKind.Deadline || item.kind == ItemKind.Exam)
  }
}
