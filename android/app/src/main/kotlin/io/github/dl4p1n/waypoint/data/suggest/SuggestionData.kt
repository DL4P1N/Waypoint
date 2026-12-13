package io.github.dl4p1n.waypoint.data.suggest

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.suggest.NextAction
import io.github.dl4p1n.waypoint.core.suggest.NotNowDeclines
import io.github.dl4p1n.waypoint.core.suggest.PastAnswer
import io.github.dl4p1n.waypoint.core.suggest.PastFinish
import io.github.dl4p1n.waypoint.core.suggest.PastSitting
import io.github.dl4p1n.waypoint.core.suggest.ReminderAnswer
import io.github.dl4p1n.waypoint.core.suggest.SuggestionHabits
import java.time.Duration
import java.time.LocalDateTime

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
