package io.github.dl4p1n.waypoint.sessions

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.session.SessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDateTime

/** What a session button did: the line to show, and the session as it is now (null once it's over). */
data class SessionReply(val text: String, val session: Session?)

/**
 * Start sessions on the shared database, for a phone that uses the shared code (the iPhone): the Android app's
 * SessionRepository, rule for rule, each change as one write. The rules are in [SessionMachine]. Sessions sync, so one
 * started here shows on the PC. [finish] checks a step off, To do's own Done, so its reminders stop as they do there.
 * [clock] is the phone's local time. [onPause] hears the item of a session put off with Pause, the PC's Not now on the
 * session card, so the suggestion and the energy buttons pass it over for a while.
 */
class SessionStore(
  private val db: WaypointDatabase,
  private val clock: () -> LocalDateTime,
  private val finish: suspend (itemId: Long) -> Unit,
  private val onPause: (itemId: Long, now: LocalDateTime) -> Unit = { _, _ -> },
) {
  private val sessions = db.sessions()

  /** Says when the session card is worth reading again: a session changed, or an item (its task or step) did. */
  fun changes(): Flow<Set<String>> = db.invalidationTracker.createFlow("activation_sessions", "items")

  /** The session going right now, caught up first, since items can be finished from anywhere. */
  suspend fun active(): Session? = write { activeIn(clock()) }

  /** The session put off with Pause, which Pick up where I left off brings back. */
  suspend fun paused(): Session? = sessions.newest(SessionStatus.Paused.name)?.toSession()

  /** What the session card shows: the one going, or else the one that's paused. */
  suspend fun current(): Session? = active() ?: paused()

  /**
   * Start now on an item, or Start with a tiny step, which goes one smaller straight away. Starting the task that's
   * paused or going picks it up where it is. Anything else going is paused first.
   */
  suspend fun start(itemId: Long, tinyStep: Boolean = false, method: String = Activation.TODO_METHOD): SessionReply {
    val now = clock()
    return write {
      val task = openItem(itemId) ?: return@write SessionReply(Activation.NOTHING_TO_PICK, activeIn(now))
      val active = activeIn(now)
      val paused = if (active?.itemId == task.id) active else sessions.pausedFor(task.id)?.toSession()
      sessions.newest(SessionStatus.Active.name)?.takeIf { it.id != paused?.id }?.let { save(it.toSession().copy(status = SessionStatus.Paused)) }

      val started =
        if (paused != null) {
          SessionMachine.pickUp(paused, now)
        } else {
          val steps = if (task.parentItemId != null) listOf(Step(task.id, task.title)) else openSteps(task.id)
          val spot = SavedSpots.spotFor(task.title, db.savedSpots().newestFirst().mapNotNull { it.toSpot() }, now)
          SessionMachine.start(task.id, task.title, steps, spot, method, now)
        }
      val saved = save(started.session)
      if (!tinyStep) return@write SessionReply(started.reply, saved)
      val smaller = SessionMachine.smaller(saved, now)
      SessionReply(smaller.reply, save(smaller.session))
    }
  }

  suspend fun didIt(): SessionReply {
    var stepDone: Long? = null
    val reply = onActive { session, now -> SessionMachine.didIt(session, session.itemId?.let { openSteps(it) }.orEmpty(), now).also { stepDone = it.stepDone } }
    // After the session's own write: To do's Done is a write of its own.
    stepDone?.let { finish(it) }
    return reply
  }

  /** Make it smaller, with the ready-made steps only. Nothing is sent anywhere. */
  suspend fun smaller(): SessionReply = onActive { session, now -> SessionMachine.smaller(session, now) }

  /** Pause: the place is kept, and the picks pass its task over for a while. */
  suspend fun pause(): SessionReply = onActive { session, now ->
    session.itemId?.let { onPause(it, now) }
    SessionMachine.pause(session)
  }

  suspend fun trial(): SessionReply = onActive { session, now -> SessionMachine.trial(session, now) }

  /** Pick up where I left off. */
  suspend fun resume(): SessionReply {
    val now = clock()
    return write {
      activeIn(now)?.let { return@write SessionReply(Activation.jobReply(it.action), it) }
      val paused = paused() ?: return@write SessionReply(Activation.NOTHING_PAUSED, null)
      val outcome = SessionMachine.resume(paused, now)
      SessionReply(outcome.reply, save(outcome.session))
    }
  }

  /** End, on the card of session [sessionId]: stops it if it's still going or paused, with nothing marked done. */
  suspend fun end(sessionId: Long): SessionReply {
    val now = clock()
    return write {
      val session = activeIn(now) ?: paused()
      if (session == null || session.id != sessionId) return@write SessionReply(Activation.SESSION_ALREADY_ENDED, session)
      SessionReply(SessionMachine.cancel(session, now).also { save(it.session) }.reply, null)
    }
  }

  /**
   * The trial's end, once: what the card says when two minutes are up. Null when nothing is due. A session put aside by
   * starting something else whose task has been checked off or removed since has nothing left to say, as in
   * [forCheckIns]: its check-in is cleared without a word, and the next one due is looked at.
   */
  suspend fun takeDuePrompt(): SessionPrompt? {
    val now = clock()
    return write {
      val going = sessions.newest(SessionStatus.Active.name)
      var said: SessionPrompt? = null
      var looking = true
      while (looking) {
        val row = sessions.nextPrompted()
        val session = row?.toSession()
        if (session?.promptAt == null || session.promptAt > now) {
          looking = false
        } else {
          val (cleared, prompt) = SessionMachine.takePrompt(session, now)
          save(cleared)
          val taskClosed = row.id != going?.id && row.itemId?.let { openItem(it) == null } == true
          if (!taskClosed) {
            said = prompt
            looking = false
          }
        }
      }
      said
    }
  }

  /**
   * The session that's going and every one with a check-in still to say (one put aside by starting something else keeps
   * its own, unless its task has been checked off or removed since), read as they're stored with nothing changed (one
   * left alone too long isn't paused here), so the notifications can look as often as they like. One that can't be read
   * is left out.
   */
  suspend fun forCheckIns(): List<Session> {
    val going = sessions.newest(SessionStatus.Active.name)
    val aside = sessions.prompted().filter { row -> row.id != going?.id && row.itemId?.let { openItem(it) == null } != true }
    return (listOfNotNull(going) + aside).mapNotNull { it.toSessionOrNull() }
  }

  /**
   * Which of these sessions are over, so a check-in still showing for one can go: ended or gone, or its task checked
   * off or removed. Read as they're stored, with nothing changed.
   */
  suspend fun over(ids: Collection<Long>): List<Long> =
    ids.filter { id ->
      val row = sessions.find(id)
      row == null ||
        (row.status != SessionStatus.Active.name && row.status != SessionStatus.Paused.name) ||
        row.itemId?.let { openItem(it) == null } == true
    }

  /** When the next trial check-in is due. */
  suspend fun nextPromptAt(): LocalDateTime? = StoredForms.readMoment(sessions.nextPrompt())

  private suspend fun onActive(change: suspend (Session, LocalDateTime) -> SessionOutcome): SessionReply {
    val now = clock()
    return write {
      val session = activeIn(now) ?: return@write SessionReply(Activation.NOTHING_IN_PROGRESS, null)
      val outcome = change(session, now)
      val saved = save(outcome.session)
      SessionReply(outcome.reply, saved.takeIf { it.status == SessionStatus.Active || it.status == SessionStatus.Paused })
    }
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

  private suspend fun openItem(id: Long): ItemEntity? = db.items().find(id)?.takeIf { !it.done && !it.canceled }

  private suspend fun openSteps(parentId: Long): List<Step> = sessions.openSteps(parentId).map { Step(it.id, it.title) }

  /** Saves a session. The database gives a new one its uid and keeps it on every change, and stamps changed_at. */
  private suspend fun save(session: Session): Session {
    if (session.id == 0L) return session.copy(id = sessions.insert(session.toEntity()))
    sessions.update(session.toEntity())
    return session
  }

  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
}

/** The row as the rules read it. One another device wrote that can't be read (a status this phone doesn't know) is null. */
fun SessionEntity.toSessionOrNull(): Session? = runCatching { toSession() }.getOrNull()

internal fun SessionEntity.toSession() =
  Session(
    id = id,
    itemId = itemId,
    taskTitle = taskTitle,
    action = action,
    status = SessionStatus.valueOf(status),
    startedAt = StoredForms.readMoment(startedAt)!!,
    begunAt = StoredForms.readMoment(begunAt),
    endedAt = StoredForms.readMoment(endedAt),
    stoppingNote = stoppingNote,
    resource = resource,
    method = method,
    stepId = stepId,
    queue = JsonStrings.read(queue),
    promptAt = StoredForms.readMoment(promptAt),
    promptKind = promptKind,
    smallerCount = smallerCount,
    touchedAt = StoredForms.readMoment(touchedAt),
    wentStale = wentStale,
  )

/** uid and changed_at are left "": the database keeps the row's uid and stamps the change (see Sync). */
internal fun Session.toEntity() =
  SessionEntity(
    id = id,
    itemId = itemId,
    taskTitle = taskTitle,
    action = action,
    status = status.name,
    startedAt = StoredForms.storeMoment(startedAt)!!,
    begunAt = StoredForms.storeMoment(begunAt),
    endedAt = StoredForms.storeMoment(endedAt),
    stoppingNote = stoppingNote,
    resource = resource,
    method = method,
    stepId = stepId,
    queue = JsonStrings.write(queue),
    promptAt = StoredForms.storeMoment(promptAt),
    promptKind = promptKind,
    smallerCount = smallerCount,
    touchedAt = StoredForms.storeMoment(touchedAt),
    wentStale = wentStale,
  )

private fun io.github.dl4p1n.waypoint.data.session.SavedSpotEntity.toSpot(): SavedSpot? =
  runCatching { SavedSpot(id, project, stopped, next, JsonStrings.read(links), JsonStrings.read(thoughts), StoredForms.readMoment(createdAt)!!) }.getOrNull()
