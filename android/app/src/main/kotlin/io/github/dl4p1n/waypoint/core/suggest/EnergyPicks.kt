package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What the energy buttons on To do ask for. */
enum class EnergyLevel {
  /** "I have 15 minutes": the most pressing thing that's small enough. */
  FifteenMinutes,

  /** "Low energy": the lightest thing, with the most pressing of those first. */
  LowEnergy,
}

/** The one thing picked, and a short plain reason. [item] is a step when the step is what to do. */
data class EnergyPick(val item: Item, val reason: String)

/**
 * Picks one thing for a short or tired stretch from dates and sizes alone, ported from the PC's EnergyPicks, so the
 * buttons work offline and give the same answer every time. Small means a step, or a task with no steps. A deadline or
 * exam with no steps is big, and is only picked when there's nothing small, to be opened and nothing more.
 */
object EnergyPicks {
  /** How far ahead a big item counts as worth opening when nothing small is left. */
  const val BIG_LOOK_AHEAD_DAYS = 7L

  const val FIFTEEN = "I have 15 minutes"
  const val LOW_ENERGY = "Low energy"

  /** The start of the reply for a pick. */
  fun heading(level: EnergyLevel): String = if (level == EnergyLevel.FifteenMinutes) "For 15 minutes" else "For low energy"

  /** What To do says once a pick has started: "For 15 minutes: Email the made-up club. It's a small one." */
  fun reply(level: EnergyLevel, pick: EnergyPick): String = "${heading(level)}: ${pick.item.title}. ${pick.reason}"

  private enum class Size {
    Step,
    Task,
    Big,
  }

  private data class Candidate(val item: Item, val parent: Item?, val size: Size, val due: LocalDate?)

  /** [declined] holds refs just turned down with Not now ([NotNowDeclines]), which are passed over. */
  fun pick(open: List<Item>, level: EnergyLevel, today: LocalDate, declined: Set<String> = emptySet()): EnergyPick? {
    val passed = NotNowDeclines.withParents(declined, open)
    val candidates =
      candidates(open, today).filter { c -> ItemRefs.of(c.item) !in passed && (c.parent == null || ItemRefs.of(c.parent) !in passed) }
    val small = candidates.filter { it.size != Size.Big }

    val order =
      if (level == EnergyLevel.FifteenMinutes) {
        compareBy<Candidate> { urgency(it.due, today) }.thenBy { it.due ?: LocalDate.MAX }.thenBy { it.size }
      } else {
        compareBy<Candidate> { if (it.size == Size.Task) 0 else 1 }.thenBy { urgency(it.due, today) }.thenBy { it.due ?: LocalDate.MAX }
      }
    small.sortedWith(order.thenBy { it.item.id }).firstOrNull()?.let { return EnergyPick(it.item, reason(it, today)) }

    val big =
      candidates
        .filter { it.size == Size.Big && it.due != null && ChronoUnit.DAYS.between(today, it.due) <= BIG_LOOK_AHEAD_DAYS }
        .sortedWith(compareBy<Candidate> { it.due }.thenBy { it.item.id })
        .firstOrNull() ?: return null
    return EnergyPick(big.item, "Nothing small is waiting, so just open it. ${duePhrase(big.due, today)}")
  }

  /** Today and earlier come first, then the next few days, then the rest, then no date. */
  private fun urgency(due: LocalDate?, today: LocalDate): Int =
    when {
      due == null -> 3
      !due.isAfter(today) -> 0
      ChronoUnit.DAYS.between(today, due) <= 3 -> 1
      else -> 2
    }

  private fun candidates(open: List<Item>, today: LocalDate): List<Candidate> =
    open.mapNotNull { item ->
      if (item.done || item.canceled || item.parentItemId != null || item.recurrence != null) return@mapNotNull null
      if (item.kind != ItemKind.Task && item.kind != ItemKind.Deadline && item.kind != ItemKind.Exam) return@mapNotNull null
      val step = open.filter { it.parentItemId == item.id && !it.done && !it.canceled }.minByOrNull { it.id }
      if (step != null) Candidate(step, item, Size.Step, step.dueDate ?: item.dueDate)
      else Candidate(item, null, if (item.kind == ItemKind.Task) Size.Task else Size.Big, item.dueDate)
    }

  private fun reason(candidate: Candidate, today: LocalDate): String {
    val what = candidate.parent?.let { "The next small step on ${it.title}." } ?: "It's a small one."
    return "$what ${duePhrase(candidate.due, today)}".trim()
  }

  private fun duePhrase(due: LocalDate?, today: LocalDate): String =
    when {
      due == null -> ""
      due.isBefore(today) -> "It's overdue."
      due == today -> "It's due today."
      else -> "It's due ${ItemGroups.dayLabel(due, today).replace("Tomorrow", "tomorrow")}."
    }
}
