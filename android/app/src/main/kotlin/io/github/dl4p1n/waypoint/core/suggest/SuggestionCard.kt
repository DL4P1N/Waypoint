package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * What the top of To do shows, worked out as the PC's TodayView.ShowSuggestion does: the suggestion with its reason,
 * or what's going on while a commitment runs, or nothing. [showsStart] is the row's Start, which steps aside while
 * the suggestion has its own, or while a session is going.
 */
data class SuggestionShown(val pick: NextActionPick? = null, val busyLine: String? = null, val showsStart: Boolean = true) {
  val showsCard: Boolean get() = pick != null || busyLine != null
}

/** The suggestion card and the buttons under it, with the PC's words. */
object SuggestionCard {
  const val START = "Start"
  const val NOT_NOW = "Not now"
  const val SAVE_SPOT = "Save my spot"

  /** How a session started here says where it came from, as the PC's TodayView does. */
  const val SUGGESTED_METHOD = "suggested"
  const val ENERGY_METHOD = "energy"
  const val MENU_METHOD = "menu"

  /** What TalkBack says for the buttons, from the PC's tooltips. */
  const val START_HINT = "Start on this, one tiny action at a time"
  const val NOT_NOW_HINT = "Suggest something else for the rest of today"
  const val ROW_START_HINT = "Start on the most pressing thing, one tiny action at a time"

  /**
   * The suggestion for [now] from everything open, whatever the filter or search say, since it's what to do next and
   * not a view of the list. It hides while a session is going, since the session has its own card.
   */
  fun shown(
    open: List<Item>,
    now: LocalDateTime,
    skipped: Set<String>,
    declined: Set<String>,
    habits: SuggestionHabits,
    sessionGoing: Boolean,
    bedtime: LocalDateTime? = null,
  ): SuggestionShown {
    if (sessionGoing) return SuggestionShown(showsStart = false)
    val live = open.filter { !it.done && !it.canceled }
    val busy = NextAction.commitments(now, live, bedtime = bedtime)
    val pick = NextAction.pick(live, busy, now, skipped, habits, declined)
    val busyLine = if (pick == null) NextAction.busyLine(busy, now) else null
    return SuggestionShown(pick, busyLine, showsStart = pick == null)
  }

  /**
   * What the row's Start begins on, the PC's Activation.PickTask: the first open top-level item that can be started,
   * in To do's date order. Null when there's nothing to start.
   */
  fun rowStart(open: List<Item>): Item? =
    open
      .filter { !it.done && !it.canceled && it.parentItemId == null && it.recurrence == null }
      .filter { it.kind == ItemKind.Task || it.kind == ItemKind.Deadline || it.kind == ItemKind.Exam || it.kind == ItemKind.Reminder }
      .sortedWith(compareBy<Item> { it.dueDate == null }.thenBy { it.dueDate ?: LocalDate.MAX }.thenBy { it.dueTime ?: LocalTime.MAX }.thenBy { it.id })
      .firstOrNull()
}
