package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toInstant

/** Something at a set time that work has to stop for. [starts] is when to stop, such as the leave time for a class. */
data class Busy(val starts: LocalDateTime, val ends: LocalDateTime, val label: String)

/** The one thing suggested at the top of To do, and one short line saying why. */
data class NextPick(val item: SuggestItem, val reason: String)

/**
 * Picks the one thing to suggest at the top of To do, as the PC's NextAction does: from dates, steps, and the schedule
 * alone, so it's instant, works offline, and gives the same answer every time. It weighs how much is left against the
 * days until it's due, and only picks something whose next sitting fits before the next commitment. It suggests
 * nothing while one is happening. [SuggestionHabits] replaces the sizes below once there's history to go on.
 */
object NextAction {
  /** One step is a short sitting. */
  const val STEP_MINUTES = 20

  /** A task with no steps is counted as a small one, the same as the energy buttons do. */
  const val TASK_MINUTES = 15

  /** A deadline or exam with no steps starts with one longer sitting. */
  const val SITTING_MINUTES = 60

  /** How much a deadline with no steps is guessed to need in all. */
  const val DEADLINE_MINUTES = 120

  /** How much studying an exam with no steps is guessed to need in all. */
  const val EXAM_MINUTES = 180

  /** How much work one day is counted as holding, so a big item needs more days. */
  const val DAY_MINUTES = 120

  /** Time kept free before a commitment, to wrap up. */
  const val BUFFER_MINUTES = 5L

  /** A free stretch shorter than this is worth naming in the reason. */
  val SHORT_STRETCH: Duration = 3.hours

  /** The PC's key for the items passed on today with the card's Not now. The phones keep it under the same name. */
  const val SKIPPED_PREFERENCE = "todo_suggestion_skipped"

  /** What bedtime is called among the commitments. It has its own card, so it's never what's "going on". */
  const val BED = "bed"

  private const val DEFAULT_EVENT_HOURS = 1L
  private const val NIGHT_HOURS = 8L
  private const val LONG_EVENT_TITLE = 24

  /** What stands for a name too long for the line. While it's going, the card just says Busy. */
  private const val UNNAMED_EVENT = "the next event"

  /**
   * The best open item to start now, or null if nothing fits. [skipped] holds the refs passed on today. Only top-level
   * tasks, deadlines, and exams count, and steps only count toward their parent. At a time of day when reminders are
   * almost always passed on, anything not pressing is ordered shortest first, so it's easier to say yes to.
   */
  fun pick(
    open: List<SuggestItem>,
    busy: List<Busy>,
    now: LocalDateTime,
    skipped: Set<String>,
    habits: SuggestionHabits = SuggestionHabits.DEFAULTS,
    declined: Set<String> = emptySet(),
  ): NextPick? {
    // Something just turned down with Not now is passed over like a skip, until its snooze window ends.
    val passed = if (declined.isNotEmpty()) skipped + NotNowDeclines.withParents(declined, open) else skipped

    val upcoming = busy.filter { it.ends > now }
    if (upcoming.any { it.starts <= now }) return null

    val next = upcoming.minByOrNull { it.starts }
    val free = next?.let { between(now, it.starts) - BUFFER_MINUTES.minutes }
    val today = now.date
    val hard = habits.isHardTime(now)

    fun shortFirst(c: Candidate) = hard && !c.pressing(today, habits)

    val best =
      candidates(open, now, passed, habits)
        .filter { free == null || it.sittingMinutes.minutes <= free }
        .sortedWith(
          compareBy<Candidate> { if (shortFirst(it)) 1 else 0 }
            .thenBy { if (shortFirst(it)) it.sittingMinutes else 0 }
            .thenBy { it.slack(today, habits) ?: Int.MAX_VALUE }
            // With the same days to spare, today's and upcoming work comes before anything left from earlier, and
            // among those from earlier the most recent comes first, so a task left weeks ago doesn't win every day.
            .thenBy { if (it.item.dueDate?.let { due -> due < today } == true) 1 else 0 }
            .thenBy { it.item.dueDate?.let { due -> if (due < today) -due.toEpochDays() else due.toEpochDays() } ?: Long.MAX_VALUE }
            .thenBy(nullsLast()) { dueAt(it.item) }
            .thenByDescending { it.workMinutes }
            .thenBy { ItemRefs.of(it.item) }
        )
        .firstOrNull() ?: return null

    val nextNamed = if (free != null && free < SHORT_STRETCH) next else null
    return NextPick(best.item, reason(best, today, nextNamed, shortFirst(best)))
  }

  /**
   * Everything work has to stop for, from the items alone: timed events and exams, plus [others] (classes and shifts,
   * for a caller that has them) and bedtime if it's known.
   */
  fun commitments(now: LocalDateTime, items: List<SuggestItem>, others: List<Busy> = emptyList(), bedtime: LocalDateTime? = null): List<Busy> {
    val found = others.toMutableList()
    for (item in items) {
      // A reminder happens at a time too, but it's nothing to stop work for.
      if (item.done || item.canceled || item.parentItemId != null || (item.kind != ItemKind.Exam && item.kind != ItemKind.Event)) continue
      val starts = dueAt(item) ?: continue
      var ends = item.endTime?.let { LocalDateTime(starts.date, it) } ?: starts.plusHours(DEFAULT_EVENT_HOURS)
      if (ends <= starts) ends = LocalDateTime(ends.date.plusDays(1), ends.time)
      found += Busy(starts, ends, eventLabel(item))
    }
    if (bedtime != null) found += Busy(bedtime, bedtime.plusHours(NIGHT_HOURS), BED)
    return found.filter { it.ends > now }.sortedBy { it.starts }
  }

  /**
   * What shows in the suggestion's place while something is going, so the empty spot doesn't look broken. Null when
   * nothing is going, or only bedtime is.
   */
  fun busyLine(busy: List<Busy>, now: LocalDateTime): String? {
    val going = busy.filter { it.starts <= now && it.ends > now && it.label != BED }.maxByOrNull { it.ends } ?: return null
    val what =
      when (going.label) {
        "class" -> "Class"
        "work" -> "Work"
        UNNAMED_EVENT -> "Busy"
        else -> going.label.replaceFirstChar { it.uppercaseChar() }
      }
    return "$what until ${TodoWords.time(going.ends.time)}. A suggestion will be here after."
  }

  /** The refs passed on with the card's Not now, kept only for the day they were passed on. */
  fun readSkipped(stored: String?, today: LocalDate): Set<String> {
    val parts = (stored ?: "").split('|', limit = 2)
    if (parts.size < 2 || parts[0] != today.toString()) return emptySet()
    return parts[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
  }

  /** The stored text with one more ref passed on today. Anything from an earlier day is dropped. */
  fun addSkipped(stored: String?, today: LocalDate, itemRef: String): String =
    "$today|${(readSkipped(stored, today) + itemRef).joinToString(",")}"

  private fun between(from: LocalDateTime, to: LocalDateTime): Duration = to.toInstant(TimeZone.UTC) - from.toInstant(TimeZone.UTC)

  private fun dueAt(item: SuggestItem): LocalDateTime? = item.dueDate?.let { date -> item.dueTime?.let { LocalDateTime(date, it) } }

  private fun eventLabel(item: SuggestItem): String = eventLabel(item.title, exam = item.kind == ItemKind.Exam)

  /** What something to be at is called in the card's words. */
  internal fun eventLabel(title: String, exam: Boolean): String =
    when {
      exam -> "the exam"
      title.length <= LONG_EVENT_TITLE -> title
      else -> UNNAMED_EVENT
    }

  private fun candidates(open: List<SuggestItem>, now: LocalDateTime, skipped: Set<String>, habits: SuggestionHabits): List<Candidate> {
    val today = now.date
    return open.mapNotNull { item ->
      if (item.done || item.canceled || item.parentItemId != null || item.repeats) return@mapNotNull null
      if (item.kind != ItemKind.Task && item.kind != ItemKind.Deadline && item.kind != ItemKind.Exam) return@mapNotNull null
      // An exam that has started is past preparing for.
      if (item.kind == ItemKind.Exam && (item.dueDate?.let { it < today } == true || dueAt(item)?.let { it <= now } == true)) return@mapNotNull null
      if (ItemRefs.of(item) in skipped) return@mapNotNull null

      val steps = open.count { it.parentItemId == item.id && !it.done && !it.canceled }
      when {
        steps > 0 -> Candidate(item, steps, habits.stepMinutes, steps * habits.stepMinutes, habits.learnedStepMinutes?.let { "steps usually take you about $it min" })
        item.kind == ItemKind.Task -> Candidate(item, 0, habits.taskMinutes, habits.taskMinutes, habits.learnedTaskMinutes?.let { "usually takes you about $it min" })
        item.kind == ItemKind.Exam -> Candidate(item, 0, habits.sittingMinutes, EXAM_MINUTES, habits.learnedSittingMinutes?.let { "your sittings usually run about $it min" })
        else -> Candidate(item, 0, habits.sittingMinutes, DEADLINE_MINUTES, habits.learnedSittingMinutes?.let { "your sittings usually run about $it min" })
      }
    }
  }

  private fun reason(candidate: Candidate, today: LocalDate, next: Busy?, shortFirst: Boolean): String {
    val parts = mutableListOf(duePhrase(candidate.item, today))
    if (candidate.steps > 0) parts += if (candidate.steps == 1) "1 step left" else "${candidate.steps} steps left"
    candidate.usual?.let { parts += it }
    if (shortFirst) parts += "a short one for this time of day"
    if (next != null) parts += "fits before ${next.label}"
    return parts.joinToString(", ")
  }

  private fun duePhrase(item: SuggestItem, today: LocalDate): String {
    val lead = if (item.kind == ItemKind.Exam) "Exam" else "Due"
    val day = item.dueDate ?: return "No due date"
    return when {
      day < today -> "Overdue"
      day == today -> "$lead today"
      day == today.plusDays(1) -> "$lead tomorrow"
      else -> "$lead ${TodoRows.dayLabel(day, today)}"
    }
  }

  /** [sittingMinutes] is the next stretch of work and [workMinutes] everything left. [usual] says where a learned size came from. */
  private data class Candidate(val item: SuggestItem, val steps: Int, val sittingMinutes: Int, val workMinutes: Int, val usual: String?) {
    /** Out of days to spare, so it goes first whatever the time of day. */
    fun pressing(today: LocalDate, habits: SuggestionHabits): Boolean = (slack(today, habits) ?: 1) <= 0

    /**
     * Days to spare once the work left is spread at a day's worth at a time, or null with no date. A deadline can be
     * worked on the day it's due, and an exam can't. Late items count as due today. A kind that usually runs late
     * loses a day, so it comes up a day sooner.
     */
    fun slack(today: LocalDate, habits: SuggestionHabits): Int? {
      val due = item.dueDate ?: return null
      val days = maxOf(0, today.daysUntil(due))
      val available = if (item.kind == ItemKind.Exam) days else days + 1
      val needed = (workMinutes + habits.dayMinutes - 1) / habits.dayMinutes
      return available - needed - habits.leadDays(item.kind)
    }
  }
}
