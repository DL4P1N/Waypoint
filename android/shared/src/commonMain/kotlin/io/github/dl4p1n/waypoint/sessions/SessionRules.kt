package io.github.dl4p1n.waypoint.sessions

import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SessionAge
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/*
 * Start sessions' rules for both phones, which are the PC's ActivationSession and WaypointDatabase.Activation, rule for
 * rule and word for word. The iPhone uses them as they are; the Android app's core/session/Activation.kt hands its
 * java.time sessions to them.
 */

enum class SessionStatus {
  Active,
  Paused,
  Finished,
  Canceled,
}

/**
 * One attempt at getting going on a task. Action is the only thing to do right now, and Queue is what follows it.
 * StepId is set while the action stands for one of the task's own steps.
 */
data class Session(
  val id: Long = 0,
  val itemId: Long?,
  val taskTitle: String,
  val action: String,
  val status: SessionStatus,
  val startedAt: LocalDateTime,
  val begunAt: LocalDateTime? = null,
  val endedAt: LocalDateTime? = null,
  val stoppingNote: String? = null,
  val resource: String? = null,
  val method: String,
  val stepId: Long? = null,
  val queue: List<String> = emptyList(),
  val promptAt: LocalDateTime? = null,
  val promptKind: String? = null,
  val smallerCount: Int = 0,
  val touchedAt: LocalDateTime? = null,
  val wentStale: Boolean = false,
) {
  /** The two-minute offer only makes sense once something has been done. */
  val canTrial: Boolean get() = begunAt != null && promptAt == null && action != Activation.KEEP_GOING

  /** The latest of when it started, when the first action was done, and when anything else was done on it. */
  val lastActivity: LocalDateTime get() = listOfNotNull(startedAt, begunAt, touchedAt).max()
}

/** One of a task's own steps, in the order they were added. */
data class Step(val id: Long, val title: String)

/** A message a session has waiting, such as the end of a trial. */
data class SessionPrompt(val headline: String, val text: String) {
  /** The check-in as the session card's own line: "Two minutes are up." */
  fun onCard(): String = "$headline."
}

/** The rules that need no AI, so getting started always works on the phone. Words are the PC's. */
object Activation {
  const val TRIAL_OFFER = "Try it for two minutes"
  const val KEEP_GOING = "Keep going, or stop here"
  const val TODO_METHOD = "todo"
  const val NOTHING_TO_PICK = "Nothing to pick yet. Add a task first."
  const val NOTHING_IN_PROGRESS = "Nothing's in progress."
  const val NOTHING_PAUSED = "Nothing's paused right now."
  const val SESSION_ALREADY_ENDED = "That session already ended, so nothing changed."
  const val TRIAL_PROMPT = "trial"
  const val TRIAL_MINUTES = 2L

  /** The row menu's two ways in, and the paused row's way back. */
  const val START_NOW = "Start now"
  const val START_TINY = "Start with a tiny step"
  const val PICK_UP = "Pick up where I left off"

  /** The session card's buttons. */
  const val DID_IT = "Did it"
  const val SMALLER = "Make it smaller"
  const val PAUSE = "Pause"
  const val END = "End"
  const val TRIAL = "Try 2 minutes"
  const val OPEN_THE_WORK = "Open the work"

  private val fallbacks =
    listOf(
      "Open it and look at it for ten seconds",
      "Get it on your screen or in your hands, and do nothing else yet",
      "Say out loud what the very first bit is",
    )

  private val STALE_TRIAL = 30.minutes

  /** A fixed action for when no better one can be had. Each ask goes smaller, then stays there. */
  fun fallback(smallerCount: Int): String = fallbacks[smallerCount.coerceIn(0, fallbacks.size - 1)]

  fun jobReply(action: String) = "Your only job right now: $action. You don't have to do the rest yet."

  /** Whether a session left alone since then is past picking up as it stands ([SessionAge]). */
  fun isStale(lastActivity: LocalDateTime, now: LocalDateTime): Boolean = SessionAge.isStale(lastActivity, now)

  fun isStaleTrial(promptAt: LocalDateTime, now: LocalDateTime): Boolean = now.toInstant(TimeZone.UTC) - promptAt.toInstant(TimeZone.UTC) > STALE_TRIAL
}

/** What a button on the session card leads to: the session as it is now, what to say, and a step to check off. */
data class SessionOutcome(val session: Session, val reply: String, val stepDone: Long? = null)

/**
 * The session card's buttons as plain steps from one state to the next. Nothing here reads the clock or the database:
 * the caller passes both in.
 */
object SessionMachine {
  /**
   * A new session's first action: the task's first open step, then the saved spot's next step, then a ready-made
   * one. Says where things were left when a spot was found.
   */
  fun start(itemId: Long, title: String, steps: List<Step>, spot: SavedSpot?, method: String, now: LocalDateTime): SessionOutcome {
    val step = steps.firstOrNull()
    val spotNext = spot?.next?.trim()?.ifEmpty { null }
    val action = step?.title ?: spotNext ?: Activation.fallback(0)
    val resource = spot?.links?.firstNotNullOfOrNull(SafeResource::check)
    val session =
      Session(itemId = itemId, taskTitle = title, action = action, status = SessionStatus.Active, startedAt = now, touchedAt = now, method = method, stepId = step?.id, resource = resource)
    val stopped = SavedSpots.describe(spot)
    return SessionOutcome(session, listOfNotNull(stopped, Activation.jobReply(action)).joinToString(" "))
  }

  /** Starting the task that's paused, or already going, picks it up where it is. */
  fun pickUp(session: Session, now: LocalDateTime): SessionOutcome =
    SessionOutcome(session.copy(status = SessionStatus.Active, promptAt = null, promptKind = null, touchedAt = now), Activation.jobReply(session.action))

  /**
   * Did it. The trial's end finishes the session. Otherwise the next queued action comes up, or the step is checked
   * off and the next open step comes up, or the two-minute offer when there are no more. [openSteps] are the task's
   * open steps right now, in order.
   */
  fun didIt(session: Session, openSteps: List<Step>, now: LocalDateTime): SessionOutcome {
    val begun = session.copy(begunAt = session.begunAt ?: now, touchedAt = now)
    if (session.action == Activation.TRIAL_OFFER || session.action == Activation.KEEP_GOING) {
      return SessionOutcome(end(begun, SessionStatus.Finished, now), "Nice. That's a real start, and you can stop here or carry on.")
    }

    if (session.queue.isNotEmpty()) {
      val next = session.queue.first()
      return SessionOutcome(begun.copy(action = next, queue = session.queue.drop(1)), "Next: $next.")
    }

    // A step started by itself, as the energy buttons start one, is the session's item too, so it isn't among the
    // item's own steps. A session on an item that's been finished is ended before this.
    val stepDone = session.stepId?.takeIf { id -> id == session.itemId || openSteps.any { it.id == id } }
    val moved = nextStep(begun, openSteps.filter { it.id != session.stepId })
    val reply = if (moved.action == Activation.TRIAL_OFFER) "Nice, you've started. Want to try it for two minutes?" else "Next: ${moved.action}."
    return SessionOutcome(moved, reply, stepDone)
  }

  /** Puts a smaller action in front of the current one, which comes back once it's done. Only the ready-made steps. */
  fun smaller(session: Session, now: LocalDateTime): SessionOutcome {
    val smaller = Activation.fallback(session.smallerCount)
    val queue = if (smaller == session.action) session.queue else listOf(session.action) + session.queue
    return SessionOutcome(session.copy(action = smaller, queue = queue, smallerCount = session.smallerCount + 1, touchedAt = now), "Smaller, then: $smaller.")
  }

  /** Stops without losing the place. Pick up where I left off brings it back. */
  fun pause(session: Session): SessionOutcome =
    SessionOutcome(session.copy(status = SessionStatus.Paused, promptAt = null, promptKind = null), "Okay, your place in ${session.taskTitle} is saved.")

  /** Pick up where I left off. */
  fun resume(session: Session, now: LocalDateTime): SessionOutcome = pickUp(session, now)

  /** End: stops with nothing marked done. */
  fun cancel(session: Session, now: LocalDateTime): SessionOutcome =
    SessionOutcome(end(session, SessionStatus.Canceled, now), "Okay, stopped. ${session.taskTitle} is still on your list.")

  /** Try 2 minutes: the card checks in once when they're up. */
  fun trial(session: Session, now: LocalDateTime): SessionOutcome =
    SessionOutcome(
      session.copy(
        promptAt = now.plusMinutes(Activation.TRIAL_MINUTES),
        promptKind = Activation.TRIAL_PROMPT,
        action = if (session.action == Activation.TRIAL_OFFER) Activation.KEEP_GOING else session.action,
        touchedAt = now,
      ),
      "Two minutes, starting now. I'll check in once, and you can stop then.",
    )

  /** The trial's end, once. A trial that's long past has nothing left to say. */
  fun takePrompt(session: Session, now: LocalDateTime): Pair<Session, SessionPrompt?> {
    val at = session.promptAt ?: return session to null
    if (at > now) return session to null
    val isTrial = session.promptKind == Activation.TRIAL_PROMPT
    val cleared = session.copy(promptAt = null, promptKind = null, action = if (isTrial) Activation.KEEP_GOING else session.action)
    val prompt =
      when {
        !isTrial -> SessionPrompt("Ready when you are", "${session.taskTitle}: ${session.action}.")
        Activation.isStaleTrial(at, now) -> null
        else -> SessionPrompt("Two minutes are up", "Nice. Keep going, or stop here. Both are fine.")
      }
    return cleared to prompt
  }

  /**
   * The session going now, caught up first. One left alone too long counts as paused. One whose task is done or gone
   * is over. One whose step was checked off elsewhere moves on to the next.
   */
  fun catchUp(session: Session, taskOpen: Boolean, stepOpen: Boolean, openSteps: List<Step>, now: LocalDateTime): Session {
    if (session.status != SessionStatus.Active) return session
    if (Activation.isStale(session.lastActivity, now)) return session.copy(status = SessionStatus.Paused, wentStale = true)
    if (session.itemId != null && !taskOpen) return end(session, SessionStatus.Finished, now)
    if (session.stepId != null && session.queue.isEmpty() && !stepOpen) return nextStep(session, openSteps)
    return session
  }

  private fun nextStep(session: Session, openSteps: List<Step>): Session {
    val next = openSteps.firstOrNull()
    return session.copy(action = next?.title ?: Activation.TRIAL_OFFER, stepId = next?.id)
  }

  private fun end(session: Session, status: SessionStatus, now: LocalDateTime) = session.copy(status = status, endedAt = now, promptAt = null, promptKind = null)
}

/** Decides what "Open the work" may open: web pages only on the phone, never anything that runs. */
object SafeResource {
  private val WEB = Regex("^https?://[^/?#\\s]+", RegexOption.IGNORE_CASE)

  fun check(text: String?): String? {
    val candidate = text?.trim()?.trim('"')?.ifEmpty { null } ?: return null
    if (candidate.any { it <= ' ' }) return null
    return candidate.takeIf { WEB.containsMatchIn(it) }
  }
}
