package io.github.dl4p1n.waypoint.core.cards

import java.time.Duration
import java.time.LocalDateTime

/**
 * "I'll do that after this", ported from the PC's AfterThis and ReminderCardHold. A card with Start left unanswered
 * for half an hour holds its item once, and it comes back once at a point the app already shows something: To do
 * opening, or right after a session ends with Did it. Whichever comes first takes it, and then it's gone, whatever the
 * answer. Nothing new is sent for it, and only the newest is ever kept, so older ones never trickle back.
 */
object AfterThis {
  /** How long a reminder card can go unanswered before its item is held. */
  val UNANSWERED: Duration = Duration.ofMinutes(30)

  /** A hold that hasn't come back by then is dropped, so nothing piles up. */
  val KEPT: Duration = Duration.ofHours(24)

  const val LEAD = "Earlier you meant to:"

  /** The one line it comes back as. */
  fun line(title: String) = "$LEAD $title"

  /** When a card shown then should be looked at. */
  fun checkAt(shownAt: LocalDateTime): LocalDateTime = shownAt.plus(UNANSWERED)

  /** Whether a card shown then has gone unanswered long enough. */
  fun due(shownAt: LocalDateTime, now: LocalDateTime): Boolean = !checkAt(shownAt).isAfter(now)

  /** A card older than a hold could last isn't held, so this never brings back a backlog. */
  fun tooOld(shownAt: LocalDateTime, now: LocalDateTime): Boolean = shownAt.isBefore(now.minus(KEPT))
}
