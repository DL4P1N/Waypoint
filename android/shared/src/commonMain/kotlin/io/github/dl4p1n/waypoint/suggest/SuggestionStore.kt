package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.session.SessionAge
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * What the suggestion and the energy buttons remember on a phone that uses the shared code (the iPhone), as the
 * Android app's SuggestionStore: what was just declined and what was passed on today, kept in [prefs] under the PC's
 * preference names (they last minutes or a day, and no device syncs them), and what's learned from sessions, History
 * and how reminders were answered, which do sync.
 */
class SuggestionStore(db: WaypointDatabase, private val prefs: KeyValues) {
  private val dao = db.suggestion()

  /** Pause on a session: its item is passed over for a snooze window. */
  fun decline(itemRef: String, now: LocalDateTime) = prefs.putString(NotNowDeclines.PREFERENCE, NotNowDeclines.add(prefs.getString(NotNowDeclines.PREFERENCE), itemRef, now))

  fun declined(now: LocalDateTime): Set<String> = NotNowDeclines.read(prefs.getString(NotNowDeclines.PREFERENCE), now)

  /** Not now on the suggestion card: passed on for the rest of today. */
  fun skip(itemRef: String, now: LocalDateTime) = prefs.putString(NextAction.SKIPPED_PREFERENCE, NextAction.addSkipped(prefs.getString(NextAction.SKIPPED_PREFERENCE), now.date, itemRef))

  fun skipped(now: LocalDateTime): Set<String> = NextAction.readSkipped(prefs.getString(NextAction.SKIPPED_PREFERENCE), now.date)

  /** The suggestion's sizes and timing, learned from the last few months. Defaults fill in wherever there's too little. */
  suspend fun habits(now: LocalDateTime): SuggestionHabits {
    val since = StoredForms.storeMoment(LocalDateTime(now.date.minusDays(SuggestionHabits.LOOK_BACK_DAYS), now.time))!!
    val sittings =
      dao.sittingsSince(since).mapNotNull { row ->
        val began = moment(row.begunAt ?: row.startedAt) ?: return@mapNotNull null
        val ended = moment(row.endedAt) ?: return@mapNotNull null
        val length = ended.toInstant(TimeZone.UTC) - began.toInstant(TimeZone.UTC)
        // A session that ran this long was set down and picked up later, so it isn't a real sitting.
        if (length > SessionAge.STALE_AFTER) return@mapNotNull null
        val kind = kind(row.kind) ?: return@mapNotNull null
        PastSitting(kind, row.stepId != null, ended, length.inWholeMilliseconds / 60_000.0)
      }
    val finishes =
      dao.finishesSince(since).mapNotNull { row ->
        val kind = kind(row.kind) ?: return@mapNotNull null
        val due = runCatching { StoredForms.readDate(row.dueDate) }.getOrNull() ?: return@mapNotNull null
        PastFinish(kind, due, (moment(row.happenedAt) ?: return@mapNotNull null).date)
      }
    val answers =
      dao.answersSince(since).mapNotNull { row ->
        val answer = ReminderAnswer.entries.firstOrNull { it.name == row.answer } ?: return@mapNotNull null
        PastAnswer(moment(row.answeredAt) ?: return@mapNotNull null, answer)
      }
    return SuggestionHabits.learn(sittings, finishes, answers, now)
  }

  /** A stored moment, or null for one that can't be read: another device wrote it, and one odd row stops nothing. */
  private fun moment(text: String?): LocalDateTime? = runCatching { StoredForms.readMoment(text) }.getOrNull()

  private fun kind(name: String): ItemKind? = ItemKind.entries.firstOrNull { it.name == name }
}
