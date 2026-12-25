package io.github.dl4p1n.waypoint.spots

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SessionAge
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.session.SavedSpotEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDateTime

/**
 * Save my spot's reads and writes, for both phones, ported from the PC's SaveHandoff and SetHandoffNext. The words and
 * rules are [SavedSpots]'. [clock] is the phone's local time. [working] names the task being worked on, for a project
 * left empty: the Android app, which runs sessions, gives its own; without one, it's read here ([sessionTitle]).
 */
class SpotStore(private val db: WaypointDatabase, private val clock: () -> LocalDateTime, private val working: (suspend () -> String?)? = null) {
  private val spots = db.savedSpots()

  /** Saves the form. Returns the problem to show when there's nothing to save, or the spot as it was kept. */
  suspend fun save(form: SpotForm): SpotCheck {
    val checked = SavedSpots.check(form, workingOn())
    if (checked is SpotCheck.Ready) {
      spots.insert(
        SavedSpotEntity(
          project = checked.project,
          stopped = checked.stopped,
          next = checked.next,
          links = JsonStrings.write(checked.links),
          thoughts = JsonStrings.write(checked.thoughts),
          createdAt = StoredForms.storeMoment(clock())!!,
        )
      )
    }
    return checked
  }

  /**
   * The answer to "What's the next thing to do when you come back?": the next step for the spot that asked, if it was
   * saved in the last hour. Returns what to say, or null when no spot is waiting.
   */
  suspend fun setNext(next: String): String? {
    if (next.isBlank()) return null
    val since = StoredForms.storeMoment(clock().minusMinutes(SavedSpots.QUESTION_WINDOW.inWholeMinutes))!!
    return db.useWriterConnection { connection ->
      connection.immediateTransaction {
        val waiting = spots.waitingForNext(since) ?: return@immediateTransaction null
        spots.setNext(waiting.id, next.trim())
        SavedSpots.nextSavedReply(waiting.project, next)
      }
    }
  }

  /** Every saved spot, newest first, for Notes' Saved spots. */
  fun observeRows(): Flow<List<SavedSpotRow>> = spots.observeAll().map { rows -> rows.map(SavedSpotRow::of) }

  suspend fun lastSaved(): LocalDateTime? = StoredForms.readMoment(spots.lastSaved())

  /** The task being worked on, or null. */
  suspend fun workingOn(): String? = if (working != null) working.invoke() else sessionTitle()

  /**
   * The task of the session going on another device, as sync brought it. This only reads: the device the session runs
   * on is the one that ends or pauses it, so one whose task is finished, or that was left alone too long, just doesn't
   * count here.
   */
  private suspend fun sessionTitle(): String? {
    val session = db.sessions().newest("Active") ?: return null
    val touched = listOfNotNull(session.startedAt, session.begunAt, session.touchedAt).mapNotNull(StoredForms::readMoment).max()
    if (SessionAge.isStale(touched, clock())) return null
    val item = session.itemId
    if (item != null && db.items().find(item)?.takeIf { !it.done && !it.canceled } == null) return null
    return session.taskTitle
  }
}
