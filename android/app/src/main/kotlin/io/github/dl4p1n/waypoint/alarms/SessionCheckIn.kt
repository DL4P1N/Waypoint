package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.core.session.SessionPrompt
import java.time.LocalDateTime

/**
 * The check-in when two minutes are up. It's said once, so while its notification can't show (notifications are off
 * for Waypoint, or for its Sessions category) it's left waiting, as a reminder is ([ReminderRound]). It goes out once
 * notifications are back, when Android says so or the app is next opened, and one that's long past by then goes
 * quietly, as one missed with the phone off does (SessionMachine.takePrompt). The session card says it itself when
 * it's looked at meanwhile. Once its session is over, one still showing is taken down ([clearOver]).
 */
class SessionCheckIn(
  private val canShow: () -> Boolean,
  private val take: suspend () -> SessionPrompt?,
  private val show: (SessionPrompt) -> Unit,
  private val showing: () -> List<Long> = { emptyList() },
  private val over: suspend (List<Long>) -> List<Long> = { emptyList() },
  private val takeDown: (Long) -> Unit = {},
) {
  /** Each time the app looks at what's due. */
  suspend fun run() {
    if (canShow()) take()?.let(show)
  }

  /** After a session or an item changes, however it changed: here, on a notification, or from the PC by a sync. */
  suspend fun clearOver() {
    val ids = showing()
    if (ids.isNotEmpty()) over(ids).forEach(takeDown)
  }

  /** For the session card, as it opens and each time it looks again: the check-in to say there, when no notification can. */
  suspend fun forCard(): SessionPrompt? = if (canShow()) null else take()

  /**
   * When to wake for the check-in that's [due]. One that's waiting because it can't show sets no alarm: it would go
   * off at once, over and over.
   */
  fun nextAt(due: LocalDateTime?, now: LocalDateTime): LocalDateTime? = due?.takeIf { canShow() || it > now }

  companion object {
    /**
     * The notification tag for a session's check-in. Two sessions can each have one waiting (one was put aside by
     * starting the other), and with one tag for all the second would take the first one's place unread.
     */
    fun tagOf(prompt: SessionPrompt): String = tagOf(prompt.sessionId)

    fun tagOf(sessionId: Long): String = "$TAG$sessionId"

    /** The session a notification's tag names, or null when it isn't a check-in's. */
    fun sessionOf(tag: String?): Long? = tag?.takeIf { it.startsWith(TAG) }?.removePrefix(TAG)?.toLongOrNull()

    private const val TAG = "session-"
  }
}
