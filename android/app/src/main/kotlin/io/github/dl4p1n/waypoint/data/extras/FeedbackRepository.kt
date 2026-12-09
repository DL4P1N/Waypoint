package io.github.dl4p1n.waypoint.data.extras

import io.github.dl4p1n.waypoint.core.Feedback
import io.github.dl4p1n.waypoint.core.FeedbackEntry
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * "This didn't help" clicks, ported from the PC's WaypointDatabase.Feedback: kept for the user to read on Settings and
 * clear when they like. Only the click, where it was, the item's title and an optional line are kept.
 */
class FeedbackRepository(private val db: WaypointDatabase, private val clock: Now) {
  private val feedback = db.feedback()

  /** Newest first. */
  fun observe(): Flow<List<FeedbackEntry>> = feedback.observe().map { list -> list.map { it.toEntry() } }

  /** Keeps one click and returns its id. The item's title is kept beside it, so it still reads after the item is gone. */
  suspend fun add(feature: String, itemId: Long?): Long {
    val title = itemId?.let { db.items().find(it)?.title }
    return feedback.insert(FeedbackEntity(at = Formats.storeMoment(clock.now())!!, feature = feature, itemId = itemId?.takeIf { title != null }, itemTitle = title))
  }

  /** Adds the optional line to a click already kept. Returns false if it was cleared meanwhile. */
  suspend fun note(id: Long, note: String?): Boolean = feedback.note(id, Feedback.cleanNote(note)) == 1

  /** Forgets all of it, and returns what was there, so Undo can put it back. */
  suspend fun clear(): List<FeedbackEntity> {
    val all = feedback.all()
    feedback.clear()
    return all
  }

  /** Puts cleared entries back as they were, uids and all, for Undo. */
  suspend fun restore(entries: List<FeedbackEntity>) = feedback.restore(entries.map { it.copy(changedAt = "") })
}
