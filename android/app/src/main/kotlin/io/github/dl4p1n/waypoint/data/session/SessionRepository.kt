package io.github.dl4p1n.waypoint.data.session

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionMachine
import io.github.dl4p1n.waypoint.core.session.SessionOutcome
import io.github.dl4p1n.waypoint.core.session.SessionPrompt
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.core.session.Step
import io.github.dl4p1n.waypoint.core.suggest.ItemRefs
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.suggest.SuggestionMemory
import io.github.dl4p1n.waypoint.data.suggest.SuggestionStore
import io.github.dl4p1n.waypoint.data.toItem
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What a session button did: the line to show, and the session as it is now (null once it's over). */
data class SessionReply(val text: String, val session: Session?)

/**
 * Start sessions and saved spots, ported from the PC's WaypointDatabase.Activation. The rules are in SessionMachine;
 * this reads and writes them, each change as one write.
 */
class SessionRepository(
  private val db: WaypointDatabase,
  private val clock: Now,
  private val todo: TodoRepository,
  var sync: ReminderSync = ReminderSync.None,
) {
  private val sessions = db.sessions()
  private val spots = db.savedSpots()
  private val cards = db.cards()

  /** What the suggestion remembers. Pause is the session card's Not now, so its item is passed over for a while. */
  var suggestion: SuggestionStore = SuggestionStore(db.suggestion(), SuggestionMemory.InMemory())

  fun now(): LocalDateTime = clock.now()

  /** The session going right now, caught up first, since items can be finished from anywhere. */
  suspend fun active(): Session? = db.withTransaction { activeIn(clock.now()) }

  /** The session put off with Pause, which Pick up where I left off brings back. */
  suspend fun paused(): Session? = sessions.newest(SessionStatus.Paused.name)?.toSession()

  /** The item of the session [paused] gives, whose row offers to pick it up. */
  fun observePausedItem(): Flow<Long?> = sessions.observeNewest(SessionStatus.Paused.name).map { it?.itemId }.distinctUntilChanged()

  /** What the session card shows: the one going, or else the one that's paused. */
  suspend fun current(): Session? = active() ?: paused()

  /**
   * Start now on an item, or Start with a tiny step, which goes one smaller straight away. Starting the task that's
   * paused or going picks it up where it is. Anything else going is paused first.
   */
  suspend fun start(itemId: Long, tinyStep: Boolean = false, method: String = Activation.TODO_METHOD): SessionReply {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val task = openItem(itemId) ?: return@withTransaction SessionReply(Activation.NOTHING_TO_PICK, activeIn(now))
        val active = activeIn(now)
        val paused = if (active?.itemId == task.id) active else sessions.pausedFor(task.id)?.toSession()

        // Starting it here means it wasn't left for after this, so no card about it holds it later.
        forgetAfterThis(task.id)
        sessions.newest(SessionStatus.Active.name)?.takeIf { it.id != paused?.id }?.let {
          save(it.toSession().copy(status = SessionStatus.Paused))
        }

        val started =
          if (paused != null) {
            SessionMachine.pickUp(paused, now)
          } else {
            val steps = if (task.parentItemId != null) listOf(Step(task.id, task.title)) else openSteps(task.id)
            val spot = SavedSpots.spotFor(task.title, spots.newestFirst().map { it.toSpot() }, now)
            SessionMachine.start(task.id, task.title, steps, spot, method, now)
          }
        val saved = save(started.session)
        if (!tinyStep) return@withTransaction SessionReply(started.reply, saved)
        val smaller = SessionMachine.smaller(saved, now)
        SessionReply(smaller.reply, save(smaller.session))
      }
    sync.rearm()
    return reply
  }

  suspend fun didIt(): SessionReply = onActive { session, now ->
    val outcome = SessionMachine.didIt(session, session.itemId?.let { openSteps(it) }.orEmpty(), now)
    outcome.stepDone?.let { todo.finish(it) }
    outcome
  }

  /** Make it smaller, with the ready-made steps only. Nothing is sent anywhere. */
  suspend fun smaller(): SessionReply = onActive { session, now -> SessionMachine.smaller(session, now) }

  /** Pause, the PC's Not now on the session card: the place is kept, and the picks pass its task over for a while. */
  suspend fun pause(): SessionReply = onActive { session, now ->
    session.itemId?.let { suggestion.decline(ItemRefs.of(it), now) }
    SessionMachine.pause(session)
  }

  suspend fun trial(): SessionReply = onActive { session, now -> SessionMachine.trial(session, now) }

  /** Pick up where I left off. */
  suspend fun resume(): SessionReply {
    val now = clock.now()
    val reply =
      db.withTransaction {
        activeIn(now)?.let { return@withTransaction SessionReply(Activation.jobReply(it.action), it) }
        val paused = paused() ?: return@withTransaction SessionReply(Activation.NOTHING_PAUSED, null)
        val outcome = SessionMachine.resume(paused, now)
        SessionReply(outcome.reply, save(outcome.session))
      }
    sync.rearm()
    return reply
  }

  /** End, on the card of session [sessionId]: stops it if it's still going or paused, with nothing marked done. */
  suspend fun end(sessionId: Long): SessionReply {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val session = activeIn(now) ?: paused()
        if (session == null || session.id != sessionId) return@withTransaction SessionReply(SESSION_ALREADY_ENDED, session)
        SessionReply(SessionMachine.cancel(session, now).also { save(it.session) }.reply, null)
      }
    sync.rearm()
    return reply
  }

  /** The trial's end, once, for a notification. */
  suspend fun takeDuePrompt(): SessionPrompt? {
    val now = clock.now()
    return db.withTransaction {
      val session = (sessions.newest(SessionStatus.Active.name) ?: sessions.newest(SessionStatus.Paused.name))?.toSession()
      if (session?.promptAt == null || session.promptAt.isAfter(now)) return@withTransaction null
      val (cleared, prompt) = SessionMachine.takePrompt(session, now)
      save(cleared)
      prompt
    }
  }

  /** When the next trial check-in is due, for the alarm. */
  suspend fun nextPromptAt(): LocalDateTime? = Formats.readMoment(sessions.nextPrompt())

  /** Whether a session on this item was started or touched since then. */
  suspend fun workedOnSince(itemId: Long, since: LocalDateTime): Boolean = sessions.workedOnSince(itemId, Formats.storeMoment(since)!!)

  /** Save my spot. Returns the problem to show when there's nothing to save, or what it says once saved. */
  suspend fun saveSpot(form: SpotForm): SpotCheck {
    val now = clock.now()
    return db.withTransaction {
      when (val checked = SavedSpots.check(form, activeIn(now)?.taskTitle)) {
        is SpotCheck.Problem -> checked
        is SpotCheck.Ready -> {
          spots.insert(
            SavedSpotEntity(
              project = checked.project,
              stopped = checked.stopped,
              next = checked.next,
              links = JsonStrings.write(checked.links),
              thoughts = JsonStrings.write(checked.thoughts),
              createdAt = Formats.storeMoment(now)!!,
            )
          )
          checked
        }
      }
    }
  }

  /**
   * The answer to "What's the next thing to do when you come back?": the next step for the spot that asked, if it was
   * saved in the last hour, as the PC's SetHandoffNext. Returns what to say, or null when no spot is waiting.
   */
  suspend fun setSpotNext(next: String): String? {
    if (next.isBlank()) return null
    val since = Formats.storeMoment(clock.now().minus(SavedSpots.QUESTION_WINDOW))!!
    return db.withTransaction {
      val waiting = spots.waitingForNext(since) ?: return@withTransaction null
      spots.setNext(waiting.id, next.trim())
      SavedSpots.nextSavedReply(waiting.project, next)
    }
  }

  /** The task being worked on, to fill in Save my spot's project. */
  suspend fun activeTaskTitle(): String? = active()?.taskTitle

  suspend fun lastSpotSaved(): LocalDateTime? = Formats.readMoment(spots.lastSaved())

  suspend fun spots(): List<SavedSpot> = spots.newestFirst().map { it.toSpot() }

  private suspend fun onActive(change: suspend (Session, LocalDateTime) -> SessionOutcome): SessionReply {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val session = activeIn(now) ?: return@withTransaction SessionReply(Activation.NOTHING_IN_PROGRESS, null)
        val outcome = change(session, now)
        val saved = save(outcome.session)
        SessionReply(outcome.reply, saved.takeIf { it.status == SessionStatus.Active || it.status == SessionStatus.Paused })
      }
    sync.rearm()
    return reply
  }

  private suspend fun activeIn(now: LocalDateTime): Session? {
    val session = sessions.newest(SessionStatus.Active.name)?.toSession() ?: return null
    val task = session.itemId?.let { openItem(it) }
    val stepOpen = session.stepId?.let { openItem(it) } != null
    val steps = task?.let { openSteps(it.id) }.orEmpty()
    val caught = SessionMachine.catchUp(session, task != null, stepOpen, steps, now)
    if (caught != session) save(caught)
    return caught.takeIf { it.status == SessionStatus.Active }
  }

  private suspend fun openItem(id: Long): Item? = db.items().find(id)?.toItem()?.takeIf { !it.done && !it.canceled }

  private suspend fun openSteps(parentId: Long): List<Step> = sessions.openSteps(parentId).map { Step(it.id, it.title) }

  private suspend fun forgetAfterThis(itemId: Long) {
    cards.dropHold(itemId)
    cards.markHeld(itemId)
  }

  /** Saves a session. The database gives a new one its uid and keeps it on every change, and stamps changed_at. */
  private suspend fun save(session: Session): Session {
    if (session.id == 0L) return session.copy(id = sessions.insert(SessionEntity.of(session)))
    sessions.update(SessionEntity.of(session))
    return session
  }

  companion object {
    const val SESSION_ALREADY_ENDED = "That session already ended, so nothing changed."
  }
}
