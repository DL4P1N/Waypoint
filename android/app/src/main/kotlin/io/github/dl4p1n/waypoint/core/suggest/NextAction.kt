package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.suggest.SuggestItem
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import kotlinx.datetime.toKotlinLocalTime
import io.github.dl4p1n.waypoint.suggest.Busy as SharedBusy
import io.github.dl4p1n.waypoint.suggest.NextAction as SharedNextAction

/*
 * The suggestion's rules are in the shared code (shared/.../suggest), which both phones run and which is checked
 * against the PC by shared/suggest/vectors.json. This package is the Android app's way in: the same names as before,
 * on the app's java.time items, each handing over to the shared rule.
 */

/** Something at a set time that work has to stop for. [starts] is when to stop, such as the leave time for a class. */
data class Busy(val starts: LocalDateTime, val ends: LocalDateTime, val label: String)

/** The one thing suggested at the top of To do, and one short line saying why. */
data class NextActionPick(val item: Item, val reason: String)

/** An item as the shared rules read it. */
internal fun Item.toSuggest(): SuggestItem =
  SuggestItem(
    id = id,
    kind = kind,
    title = title,
    dueDate = dueDate?.toKotlinLocalDate(),
    dueTime = dueTime?.toKotlinLocalTime(),
    endTime = endTime?.toKotlinLocalTime(),
    done = done,
    canceled = canceled,
    parentItemId = parentItemId,
    repeats = recurrence != null,
  )

/** The app's items beside the same ones as the shared rules read them, to find the app's item a rule picked. */
internal class SuggestItems(val items: List<Item>) {
  val shared: List<SuggestItem> = items.map { it.toSuggest() }

  fun itemOf(picked: SuggestItem): Item = items[shared.indexOfFirst { it === picked }]
}

private fun Busy.toShared() = SharedBusy(starts.toKotlinLocalDateTime(), ends.toKotlinLocalDateTime(), label)

/**
 * Picks the one thing to suggest at the top of To do, as the PC's NextAction does: from dates, steps, and the
 * schedule alone, so it's instant, works offline, and gives the same answer every time. The rules are the shared
 * NextAction's. [SuggestionHabits] replaces the sizes below once there's history to go on.
 */
object NextAction {
  /** One step is a short sitting. */
  const val STEP_MINUTES = SharedNextAction.STEP_MINUTES

  /** A task with no steps is counted as a small one, the same as the energy buttons do. */
  const val TASK_MINUTES = SharedNextAction.TASK_MINUTES

  /** A deadline or exam with no steps starts with one longer sitting. */
  const val SITTING_MINUTES = SharedNextAction.SITTING_MINUTES

  /** How much a deadline with no steps is guessed to need in all. */
  const val DEADLINE_MINUTES = SharedNextAction.DEADLINE_MINUTES

  /** How much studying an exam with no steps is guessed to need in all. */
  const val EXAM_MINUTES = SharedNextAction.EXAM_MINUTES

  /** How much work one day is counted as holding, so a big item needs more days. */
  const val DAY_MINUTES = SharedNextAction.DAY_MINUTES

  /** Time kept free before a commitment, to wrap up. */
  const val BUFFER_MINUTES = SharedNextAction.BUFFER_MINUTES

  /** A free stretch shorter than this is worth naming in the reason. */
  val SHORT_STRETCH: Duration = Duration.ofHours(SharedNextAction.SHORT_STRETCH.inWholeHours)

  /** The PC's key for the items passed on today with the card's Not now. The phone keeps it under the same name. */
  const val SKIPPED_PREFERENCE = SharedNextAction.SKIPPED_PREFERENCE

  /**
   * The best open item to start now, or null if nothing fits. [skipped] holds the refs passed on today. Only top-level
   * tasks, deadlines, and exams count, and steps only count toward their parent. At a time of day when reminders are
   * almost always passed on, anything not pressing is ordered shortest first, so it's easier to say yes to.
   */
  fun pick(
    open: List<Item>,
    busy: List<Busy>,
    now: LocalDateTime,
    skipped: Set<String>,
    habits: SuggestionHabits = SuggestionHabits.DEFAULTS,
    declined: Set<String> = emptySet(),
  ): NextActionPick? {
    val items = SuggestItems(open)
    val pick = SharedNextAction.pick(items.shared, busy.map { it.toShared() }, now.toKotlinLocalDateTime(), skipped, habits.toShared(), declined) ?: return null
    return NextActionPick(items.itemOf(pick.item), pick.reason)
  }

  /**
   * Everything work has to stop for, from the items alone: timed events and exams, plus [others] (classes and shifts,
   * once the phone keeps them) and bedtime if it's known.
   */
  fun commitments(now: LocalDateTime, items: List<Item>, others: List<Busy> = emptyList(), bedtime: LocalDateTime? = null): List<Busy> =
    SharedNextAction.commitments(now.toKotlinLocalDateTime(), items.map { it.toSuggest() }, others.map { it.toShared() }, bedtime?.toKotlinLocalDateTime())
      .map { Busy(it.starts.toJavaLocalDateTime(), it.ends.toJavaLocalDateTime(), it.label) }

  /**
   * What shows in the suggestion's place while something is going, so the empty spot doesn't look broken. Null when
   * nothing is going, or only bedtime is.
   */
  fun busyLine(busy: List<Busy>, now: LocalDateTime): String? = SharedNextAction.busyLine(busy.map { it.toShared() }, now.toKotlinLocalDateTime())

  /** The refs passed on with the card's Not now, kept only for the day they were passed on. */
  fun readSkipped(stored: String?, today: LocalDate): Set<String> = SharedNextAction.readSkipped(stored, today.toKotlinLocalDate())

  /** The stored text with one more ref passed on today. Anything from an earlier day is dropped. */
  fun addSkipped(stored: String?, today: LocalDate, itemRef: String): String = SharedNextAction.addSkipped(stored, today.toKotlinLocalDate(), itemRef)
}
