package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import kotlinx.datetime.LocalDateTime

/**
 * What the top of To do shows, worked out as the PC's TodayView.ShowSuggestion does: the suggestion with its reason,
 * or what's going on while a commitment runs, or nothing. [showsStart] is the row's Start, which steps aside while
 * the suggestion has its own, or while a session is going.
 */
data class Suggestion(val pick: NextPick? = null, val busyLine: String? = null, val showsStart: Boolean = true) {
  val showsCard: Boolean get() = pick != null || busyLine != null
}

/** The suggestion card and the buttons under it, with the PC's words. */
object SuggestionCard {
  const val START = "Start"
  const val NOT_NOW = "Not now"
  const val SAVE_SPOT = "Save my spot"

  /** On the card of the session that's going: opens it again. */
  const val OPEN = "Open"

  /** How a session started here says where it came from, as the PC's TodayView does. */
  const val SUGGESTED_METHOD = "suggested"
  const val ENERGY_METHOD = "energy"
  const val MENU_METHOD = "menu"

  /** What a screen reader says for the buttons, from the PC's tooltips. */
  const val START_HINT = "Start on this, one tiny action at a time"
  const val NOT_NOW_HINT = "Suggest something else for the rest of today"
  const val ROW_START_HINT = "Start on the most pressing thing, one tiny action at a time"

  /**
   * The suggestion for [now] from everything open, whatever the filter or search say, since it's what to do next and
   * not a view of the list. It hides while a session is going ([sessionGoing]), since the session has its own card,
   * and during the bedtime wind-down ([windingDown]), which has its own too.
   * [others] is what else work has to stop for, beside the timed events and exams among the items, and [quiet] the
   * items waiting on someone, which aren't picked.
   */
  fun shown(
    open: List<SuggestItem>,
    now: LocalDateTime,
    skipped: Set<String>,
    declined: Set<String>,
    habits: SuggestionHabits,
    sessionGoing: Boolean,
    bedtime: LocalDateTime? = null,
    others: List<Busy> = emptyList(),
    quiet: Set<Long> = emptySet(),
    windingDown: Boolean = false,
  ): Suggestion {
    if (sessionGoing) return Suggestion(showsStart = false)
    if (windingDown) return Suggestion()
    val live = open.filter { !it.done && !it.canceled }
    val busy = NextAction.commitments(now, live, others, bedtime)
    val pick = NextAction.pick(live.filter { it.id !in quiet }, busy, now, skipped, habits, declined)
    val busyLine = if (pick == null) NextAction.busyLine(busy, now) else null
    return Suggestion(pick, busyLine, showsStart = pick == null)
  }

  /**
   * What the row's Start begins on, the PC's Activation.PickTask: the first open top-level item that can be started,
   * in To do's date order. Null when there's nothing to start.
   */
  fun rowStart(open: List<SuggestItem>): SuggestItem? =
    open
      .filter { !it.done && !it.canceled && it.parentItemId == null && !it.repeats }
      .filter { it.kind == ItemKind.Task || it.kind == ItemKind.Deadline || it.kind == ItemKind.Exam || it.kind == ItemKind.Reminder }
      .sortedWith(compareBy<SuggestItem> { it.dueDate == null }.thenBy(nullsLast()) { it.dueDate }.thenBy(nullsLast()) { it.dueTime }.thenBy { it.id })
      .firstOrNull()
}
