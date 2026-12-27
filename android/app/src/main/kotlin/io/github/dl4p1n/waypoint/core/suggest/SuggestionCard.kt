package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.suggest.Busy
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.suggest.SuggestionCard as SharedCard

/**
 * What the top of To do shows, worked out as the PC's TodayView.ShowSuggestion does: the suggestion with its reason,
 * or what's going on while a commitment runs, or nothing. [showsStart] is the row's Start, which steps aside while
 * the suggestion has its own, or while a session is going. [session] is that session, whose own card is the way back
 * into it, as the PC's session card stays up in Ask.
 */
data class SuggestionShown(
  val pick: NextActionPick? = null,
  val busyLine: String? = null,
  val showsStart: Boolean = true,
  val session: Session? = null,
) {
  val showsCard: Boolean get() = pick != null || busyLine != null
}

/** The suggestion card and the buttons under it, with the PC's words. The rules are the shared SuggestionCard's. */
object SuggestionCard {
  const val START = SharedCard.START
  const val NOT_NOW = SharedCard.NOT_NOW
  const val SAVE_SPOT = SharedCard.SAVE_SPOT

  /** On the card of the session that's going: opens it again. */
  const val OPEN = SharedCard.OPEN

  /** How a session started here says where it came from, as the PC's TodayView does. */
  const val SUGGESTED_METHOD = SharedCard.SUGGESTED_METHOD
  const val ENERGY_METHOD = SharedCard.ENERGY_METHOD
  const val MENU_METHOD = SharedCard.MENU_METHOD

  /** What TalkBack says for the buttons, from the PC's tooltips. */
  const val START_HINT = SharedCard.START_HINT
  const val NOT_NOW_HINT = SharedCard.NOT_NOW_HINT
  const val ROW_START_HINT = SharedCard.ROW_START_HINT

  /**
   * The suggestion for [now] from everything open, whatever the filter or search say, since it's what to do next and
   * not a view of the list. It hides while a session is going, since the session has its own card, and during the
   * bedtime wind-down.
   */
  fun shown(
    open: List<Item>,
    now: LocalDateTime,
    skipped: Set<String>,
    declined: Set<String>,
    habits: SuggestionHabits,
    session: Session?,
    bedtime: LocalDateTime? = null,
    others: List<Busy> = emptyList(),
    quiet: Set<Long> = emptySet(),
    windingDown: Boolean = false,
  ): SuggestionShown {
    val items = SuggestItems(open)
    val shown = SharedCard.shown(items.shared, now.toKotlinLocalDateTime(), skipped, declined, habits.toShared(), sessionGoing = session != null, bedtime = bedtime?.toKotlinLocalDateTime(), others = others, quiet = quiet, windingDown = windingDown)
    return SuggestionShown(shown.pick?.let { NextActionPick(items.itemOf(it.item), it.reason) }, shown.busyLine, shown.showsStart, session)
  }

  /**
   * What the row's Start begins on, the PC's Activation.PickTask: the first open top-level item that can be started,
   * in To do's date order. Null when there's nothing to start.
   */
  fun rowStart(open: List<Item>): Item? {
    val items = SuggestItems(open)
    return SharedCard.rowStart(items.shared)?.let(items::itemOf)
  }
}
