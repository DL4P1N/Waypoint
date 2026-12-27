package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.time.minusDays
import kotlin.math.floor
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** One finished Start session: the kind of item it was on, whether it was working through steps, and how long it ran. */
data class PastSitting(val kind: ItemKind, val onSteps: Boolean, val endedAt: LocalDateTime, val minutes: Double)

/** One item checked off, with the day it was due and the day it was done. */
data class PastFinish(val kind: ItemKind, val dueDate: LocalDate, val doneOn: LocalDate)

/** How a startable reminder was answered. "10 more minutes" isn't kept, since it isn't an answer yet. */
enum class ReminderAnswer {
  Started,
  NotNow,
}

data class PastAnswer(val at: LocalDateTime, val answer: ReminderAnswer)

/**
 * What the suggestion has learned from what already happened, with nothing extra asked of the user, as the PC's
 * SuggestionHabits. Each size is null until there's enough to go on, and then it's the middle value, rounded and kept
 * inside fixed bounds, so one odd session can't swing it. [runsLate] holds the kinds usually checked off after their
 * due day, which then start a day earlier. [hardBlocks] holds the three-hour parts of the day when reminders almost
 * always get Not now, and then a short item goes first.
 */
data class SuggestionHabits(
  val learnedStepMinutes: Int? = null,
  val learnedTaskMinutes: Int? = null,
  val learnedSittingMinutes: Int? = null,
  val learnedDayMinutes: Int? = null,
  val runsLate: List<ItemKind> = emptyList(),
  val hardBlocks: List<Int> = emptyList(),
) {
  val stepMinutes: Int get() = learnedStepMinutes ?: NextAction.STEP_MINUTES
  val taskMinutes: Int get() = learnedTaskMinutes ?: NextAction.TASK_MINUTES
  val sittingMinutes: Int get() = learnedSittingMinutes ?: NextAction.SITTING_MINUTES
  val dayMinutes: Int get() = learnedDayMinutes ?: NextAction.DAY_MINUTES

  /** One extra day of lead for a kind that usually runs late, and none otherwise. */
  fun leadDays(kind: ItemKind?): Int = if (kind in runsLate) 1 else 0

  /** Whether reminders around this time are almost always passed on. */
  fun isHardTime(at: LocalDateTime): Boolean = at.hour / BLOCK_HOURS in hardBlocks

  companion object {
    /** Only the last three months count, so old habits fade on their own. */
    const val LOOK_BACK_DAYS = 90L

    /** How many of something it takes before it changes a guess. */
    const val MIN_SAMPLES = 5

    /** Shorter than this is a session started by mistake. */
    const val SHORTEST_SITTING = 3.0

    /** Longer than this is a session left running, not one sitting. */
    const val LONGEST_SITTING = 180.0

    /** A part of the day is hard when at least this share of its reminder answers were Not now. */
    const val HARD_SHARE = 0.8

    const val BLOCK_HOURS = 3

    val STEP_BOUNDS = 10..30
    val TASK_BOUNDS = 10..45
    val SITTING_BOUNDS = 30..90
    val DAY_BOUNDS = 60..180

    val DEFAULTS = SuggestionHabits()

    /** Works it all out from what's kept. The same inputs and now always give the same answer. */
    fun learn(sittings: List<PastSitting>, finishes: List<PastFinish>, answers: List<PastAnswer>, now: LocalDateTime): SuggestionHabits {
      val since = LocalDateTime(now.date.minusDays(LOOK_BACK_DAYS), now.time)
      val counted = sittings.filter { it.endedAt > since && it.endedAt <= now && it.minutes in SHORTEST_SITTING..LONGEST_SITTING }

      val step = typical(counted.filter { it.onSteps }.map { it.minutes }, STEP_BOUNDS, 5)
      val task = typical(counted.filter { !it.onSteps && it.kind == ItemKind.Task }.map { it.minutes }, TASK_BOUNDS, 5)
      val sitting = typical(counted.filter { !it.onSteps && (it.kind == ItemKind.Deadline || it.kind == ItemKind.Exam) }.map { it.minutes }, SITTING_BOUNDS, 5)
      val day = typical(counted.groupBy { it.endedAt.date }.values.map { group -> group.sumOf { it.minutes } }, DAY_BOUNDS, 15)

      val sinceDay = since.date
      val late =
        finishes
          .filter { it.doneOn > sinceDay && (it.kind == ItemKind.Task || it.kind == ItemKind.Deadline) }
          .groupBy { it.kind }
          .filter { (_, group) -> group.size >= MIN_SAMPLES && group.count { it.doneOn > it.dueDate } * 2 > group.size }
          .keys
          .sortedBy { it.ordinalOnPc() }

      val hard =
        answers
          .filter { it.at > since && it.at <= now }
          .groupBy { it.at.hour / BLOCK_HOURS }
          .filter { (_, group) -> group.size >= MIN_SAMPLES && group.count { it.answer == ReminderAnswer.NotNow } >= group.size * HARD_SHARE }
          .keys
          .sorted()

      return SuggestionHabits(step, task, sitting, day, late, hard)
    }

    /** The middle value rounded to a step and kept in bounds, or null with too few to go on. */
    fun typical(values: List<Double>, bounds: IntRange, roundTo: Int): Int? {
      val sorted = values.sorted()
      if (sorted.size < MIN_SAMPLES) return null
      val middle = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
      val rounded = awayFromZero(middle / roundTo).toInt() * roundTo
      return rounded.coerceIn(bounds.first, bounds.last)
    }

    /** C#'s Math.Round with MidpointRounding.AwayFromZero, for the positive values here. */
    private fun awayFromZero(value: Double): Double = floor(value + 0.5)

    /** The PC orders kinds Task, Deadline, ... (its enum's order), which is what sorting runsLate follows. */
    private fun ItemKind.ordinalOnPc(): Int = if (this == ItemKind.Task) 0 else 1
  }
}
