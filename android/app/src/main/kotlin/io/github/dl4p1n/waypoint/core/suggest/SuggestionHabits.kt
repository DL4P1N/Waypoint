package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.suggest.PastAnswer as SharedAnswer
import io.github.dl4p1n.waypoint.suggest.PastFinish as SharedFinish
import io.github.dl4p1n.waypoint.suggest.PastSitting as SharedSitting
import io.github.dl4p1n.waypoint.suggest.SuggestionHabits as SharedHabits

/** One finished Start session: the kind of item it was on, whether it was working through steps, and how long it ran. */
data class PastSitting(val kind: ItemKind, val onSteps: Boolean, val endedAt: LocalDateTime, val minutes: Double)

/** One item checked off, with the day it was due and the day it was done. */
data class PastFinish(val kind: ItemKind, val dueDate: LocalDate, val doneOn: LocalDate)

/** How a startable reminder was answered. "10 more minutes" isn't kept, since it isn't an answer yet. */
typealias ReminderAnswer = io.github.dl4p1n.waypoint.suggest.ReminderAnswer

data class PastAnswer(val at: LocalDateTime, val answer: ReminderAnswer)

/**
 * What the suggestion has learned from what already happened, with nothing extra asked of the user, as the PC's
 * SuggestionHabits. Each size is null until there's enough to go on, and then it's the middle value, rounded and
 * kept inside fixed bounds, so one odd session can't swing it. [runsLate] holds the kinds usually checked off after
 * their due day, which then start a day earlier. [hardBlocks] holds the three-hour parts of the day when reminders
 * almost always get Not now, and then a short item goes first. The learning is the shared SuggestionHabits'.
 */
data class SuggestionHabits(
  val learnedStepMinutes: Int? = null,
  val learnedTaskMinutes: Int? = null,
  val learnedSittingMinutes: Int? = null,
  val learnedDayMinutes: Int? = null,
  val runsLate: List<ItemKind> = emptyList(),
  val hardBlocks: List<Int> = emptyList(),
) {
  val stepMinutes: Int get() = toShared().stepMinutes
  val taskMinutes: Int get() = toShared().taskMinutes
  val sittingMinutes: Int get() = toShared().sittingMinutes
  val dayMinutes: Int get() = toShared().dayMinutes

  /** One extra day of lead for a kind that usually runs late, and none otherwise. */
  fun leadDays(kind: ItemKind): Int = toShared().leadDays(kind)

  /** Whether reminders around this time are almost always passed on. */
  fun isHardTime(at: LocalDateTime): Boolean = toShared().isHardTime(at.toKotlinLocalDateTime())

  /** The same habits as the shared rules read them. */
  internal fun toShared() = SharedHabits(learnedStepMinutes, learnedTaskMinutes, learnedSittingMinutes, learnedDayMinutes, runsLate, hardBlocks)

  companion object {
    /** Only the last three months count, so old habits fade on their own. */
    const val LOOK_BACK_DAYS = SharedHabits.LOOK_BACK_DAYS

    /** How many of something it takes before it changes a guess. */
    const val MIN_SAMPLES = SharedHabits.MIN_SAMPLES

    /** Shorter than this is a session started by mistake. */
    const val SHORTEST_SITTING = SharedHabits.SHORTEST_SITTING

    /** Longer than this is a session left running, not one sitting. */
    const val LONGEST_SITTING = SharedHabits.LONGEST_SITTING

    /** A part of the day is hard when at least this share of its reminder answers were Not now. */
    const val HARD_SHARE = SharedHabits.HARD_SHARE

    const val BLOCK_HOURS = SharedHabits.BLOCK_HOURS

    val STEP_BOUNDS = SharedHabits.STEP_BOUNDS
    val TASK_BOUNDS = SharedHabits.TASK_BOUNDS
    val SITTING_BOUNDS = SharedHabits.SITTING_BOUNDS
    val DAY_BOUNDS = SharedHabits.DAY_BOUNDS

    val DEFAULTS = SuggestionHabits()

    /** Works it all out from what's kept. The same inputs and now always give the same answer. */
    fun learn(sittings: List<PastSitting>, finishes: List<PastFinish>, answers: List<PastAnswer>, now: LocalDateTime): SuggestionHabits {
      val learned =
        SharedHabits.learn(
          sittings.map { SharedSitting(it.kind, it.onSteps, it.endedAt.toKotlinLocalDateTime(), it.minutes) },
          finishes.map { SharedFinish(it.kind, it.dueDate.toKotlinLocalDate(), it.doneOn.toKotlinLocalDate()) },
          answers.map { SharedAnswer(it.at.toKotlinLocalDateTime(), it.answer) },
          now.toKotlinLocalDateTime(),
        )
      return SuggestionHabits(learned.learnedStepMinutes, learned.learnedTaskMinutes, learned.learnedSittingMinutes, learned.learnedDayMinutes, learned.runsLate, learned.hardBlocks)
    }

    /** The middle value rounded to a step and kept in bounds, or null with too few to go on. */
    fun typical(values: List<Double>, bounds: IntRange, roundTo: Int): Int? = SharedHabits.typical(values, bounds, roundTo)
  }
}
