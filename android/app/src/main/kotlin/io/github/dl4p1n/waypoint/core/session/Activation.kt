package io.github.dl4p1n.waypoint.core.session

import io.github.dl4p1n.waypoint.sessions.Activation as SharedActivation
import io.github.dl4p1n.waypoint.sessions.Session as SharedSession
import io.github.dl4p1n.waypoint.sessions.SessionMachine as SharedMachine
import io.github.dl4p1n.waypoint.sessions.SessionOutcome as SharedOutcome
import java.time.Duration
import java.time.LocalDateTime
import kotlin.time.toJavaDuration
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime

/*
 * Start sessions as the Android app sees them, on java.time. The rules themselves are the shared ones
 * (sessions/SessionRules.kt), the same the iPhone runs: everything here hands its session over and takes the answer
 * back, so the two phones can't drift apart. What "Open the work" may open is still decided here ([SafeResource]).
 */

typealias SessionStatus = io.github.dl4p1n.waypoint.sessions.SessionStatus

/**
 * One attempt at getting going on a task, ported from the PC's ActivationSession. Action is the only thing to do right
 * now, and Queue is what follows it. StepId is set while the action stands for one of the task's own steps.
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

/** The session as the shared rules take it: the same fields, on kotlinx-datetime. */
internal fun Session.toShared() =
  SharedSession(
    id = id,
    itemId = itemId,
    taskTitle = taskTitle,
    action = action,
    status = status,
    startedAt = startedAt.toKotlinLocalDateTime(),
    begunAt = begunAt?.toKotlinLocalDateTime(),
    endedAt = endedAt?.toKotlinLocalDateTime(),
    stoppingNote = stoppingNote,
    resource = resource,
    method = method,
    stepId = stepId,
    queue = queue,
    promptAt = promptAt?.toKotlinLocalDateTime(),
    promptKind = promptKind,
    smallerCount = smallerCount,
    touchedAt = touchedAt?.toKotlinLocalDateTime(),
    wentStale = wentStale,
  )

internal fun SharedSession.toApp() =
  Session(
    id = id,
    itemId = itemId,
    taskTitle = taskTitle,
    action = action,
    status = status,
    startedAt = startedAt.toJavaLocalDateTime(),
    begunAt = begunAt?.toJavaLocalDateTime(),
    endedAt = endedAt?.toJavaLocalDateTime(),
    stoppingNote = stoppingNote,
    resource = resource,
    method = method,
    stepId = stepId,
    queue = queue,
    promptAt = promptAt?.toJavaLocalDateTime(),
    promptKind = promptKind,
    smallerCount = smallerCount,
    touchedAt = touchedAt?.toJavaLocalDateTime(),
    wentStale = wentStale,
  )

/** One of a task's own steps, in the order they were added. */
typealias Step = io.github.dl4p1n.waypoint.sessions.Step

/** A message a session has waiting, such as the end of a trial. [sessionId] is whose it is, so each session's notification is its own. */
data class SessionPrompt(val headline: String, val text: String, val sessionId: Long = 0)

/** The check-in as the session card's own line, for when no notification can say it: "Two minutes are up." */
fun SessionPrompt.onCard(): String = "$headline."

/** The rules that need no AI, so getting started always works on the phone. Words are the PC's. */
object Activation {
  const val TRIAL_OFFER = SharedActivation.TRIAL_OFFER
  const val KEEP_GOING = SharedActivation.KEEP_GOING
  const val REMINDER_METHOD = "reminder"
  const val TODO_METHOD = SharedActivation.TODO_METHOD
  const val NOTHING_TO_PICK = SharedActivation.NOTHING_TO_PICK
  const val NOTHING_IN_PROGRESS = SharedActivation.NOTHING_IN_PROGRESS
  const val NOTHING_PAUSED = SharedActivation.NOTHING_PAUSED
  const val TRIAL_PROMPT = SharedActivation.TRIAL_PROMPT
  const val RESUME_PROMPT = "resume"
  const val TRIAL_MINUTES = SharedActivation.TRIAL_MINUTES

  /** The row menu's two ways in, and the paused row's way back. */
  const val START_NOW = SharedActivation.START_NOW
  const val START_TINY = SharedActivation.START_TINY
  const val PICK_UP = SharedActivation.PICK_UP

  val STALE_AFTER: Duration = SessionAge.STALE_AFTER.toJavaDuration()

  /** A fixed action for when no better one can be had. Each ask goes smaller, then stays there. */
  fun fallback(smallerCount: Int): String = SharedActivation.fallback(smallerCount)

  fun jobReply(action: String) = SharedActivation.jobReply(action)

  /** Whether a session left alone since then is past picking up as it stands ([SessionAge]). */
  fun isStale(lastActivity: LocalDateTime, now: LocalDateTime): Boolean = SessionAge.isStale(lastActivity.toKotlinLocalDateTime(), now.toKotlinLocalDateTime())

  fun isStaleTrial(promptAt: LocalDateTime, now: LocalDateTime): Boolean = SharedActivation.isStaleTrial(promptAt.toKotlinLocalDateTime(), now.toKotlinLocalDateTime())
}

/** What a button on the session card leads to: the session as it is now, what to say, and a step to check off. */
data class SessionOutcome(val session: Session, val reply: String, val stepDone: Long? = null)

/**
 * The session card's buttons as plain steps from one state to the next, the PC's WaypointDatabase.Activation. Each is
 * the shared SessionMachine's step of the same name. Nothing here reads the clock or the database: the caller passes
 * both in.
 */
object SessionMachine {
  /**
   * A new session's first action: the task's first open step, then the saved spot's next step, then a ready-made
   * one. Says where things were left when a spot was found.
   */
  fun start(itemId: Long, title: String, steps: List<Step>, spot: SavedSpot?, method: String, now: LocalDateTime): SessionOutcome {
    val outcome = SharedMachine.start(itemId, title, steps, spot, method, now.k).toApp()
    // What may be opened is this phone's own check.
    return outcome.copy(session = outcome.session.copy(resource = spot?.links?.firstNotNullOfOrNull(SafeResource::check)))
  }

  /** Starting the task that's paused, or already going, picks it up where it is. */
  fun pickUp(session: Session, now: LocalDateTime): SessionOutcome = SharedMachine.pickUp(session.toShared(), now.k).toApp()

  /**
   * Did it. The trial's end finishes the session. Otherwise the next queued action comes up, or the step is checked
   * off and the next open step comes up, or the two-minute offer when there are no more. [openSteps] are the task's
   * open steps right now, in order.
   */
  fun didIt(session: Session, openSteps: List<Step>, now: LocalDateTime): SessionOutcome = SharedMachine.didIt(session.toShared(), openSteps, now.k).toApp()

  /** Puts a smaller action in front of the current one, which comes back once it's done. Only the ready-made steps. */
  fun smaller(session: Session, now: LocalDateTime): SessionOutcome = SharedMachine.smaller(session.toShared(), now.k).toApp()

  /** Stops without losing the place. Pick up where I left off brings it back. */
  fun pause(session: Session): SessionOutcome = SharedMachine.pause(session.toShared()).toApp()

  /** Pick up where I left off. */
  fun resume(session: Session, now: LocalDateTime): SessionOutcome = SharedMachine.resume(session.toShared(), now.k).toApp()

  /** End: stops with nothing marked done. */
  fun cancel(session: Session, now: LocalDateTime): SessionOutcome = SharedMachine.cancel(session.toShared(), now.k).toApp()

  /** Try 2 minutes: the card checks in once when they're up. */
  fun trial(session: Session, now: LocalDateTime): SessionOutcome = SharedMachine.trial(session.toShared(), now.k).toApp()

  /** The trial's end, once. A trial that's long past has nothing left to say. */
  fun takePrompt(session: Session, now: LocalDateTime): Pair<Session, SessionPrompt?> {
    val (cleared, prompt) = SharedMachine.takePrompt(session.toShared(), now.k)
    return cleared.toApp() to prompt?.let { SessionPrompt(it.headline, it.text, session.id) }
  }

  /**
   * The session going now, caught up first. One left alone too long counts as paused. One whose task is done or gone
   * is over. One whose step was checked off elsewhere moves on to the next.
   */
  fun catchUp(session: Session, taskOpen: Boolean, stepOpen: Boolean, openSteps: List<Step>, now: LocalDateTime): Session =
    SharedMachine.catchUp(session.toShared(), taskOpen, stepOpen, openSteps, now.k).toApp()

  private val LocalDateTime.k get() = toKotlinLocalDateTime()

  private fun SharedOutcome.toApp() = SessionOutcome(session.toApp(), reply, stepDone)
}

/** Decides what "Open the work" may open: web pages only on the phone, never anything that runs. */
object SafeResource {
  fun check(text: String?): String? {
    val candidate = text?.trim()?.trim('"')?.ifEmpty { null } ?: return null
    val uri = runCatching { java.net.URI(candidate) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    return if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()) candidate else null
  }
}
