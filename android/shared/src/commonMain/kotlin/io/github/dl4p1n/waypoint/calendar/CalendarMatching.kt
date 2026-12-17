package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** An open typed item that may be the same as a calendar event. */
data class MatchItem(val id: Long, val kind: ItemKind, val title: String, val date: LocalDate, val time: LocalTime?)

/** A calendar occurrence that may be matched: its local date and start time, or no time when it's all-day. */
data class MatchEvent(val id: Long, val type: EventType, val title: String, val date: LocalDate, val time: LocalTime?)

/**
 * Whether a typed item and a calendar event are the same thing (docs/design/general-calendar-plan.md 2.5), so To do shows
 * them as one row. The Android app's core/calendar/CalendarMatching.kt (itself the PC's CalendarMatching.cs), ported
 * to kotlinx-datetime. All of these must hold:
 * 1. The same local date.
 * 2. The titles match once normalized: one contains the other, or at least [WORD_OVERLAP] of the longer one's words
 *    are in both.
 * 3. Both start within [TIME_APART] of each other. One with no time has nothing to disagree with.
 * 4. Their kinds fit: a Deadline or Task with a Deadline, an Exam with an Exam, an Event or Reminder with a class,
 *    appointment, event or shift.
 */
class CalendarMatching(private val guesser: EventGuesser) {
  fun isSame(kind: ItemKind, itemTitle: String, itemDate: LocalDate, itemTime: LocalTime?, type: EventType, eventTitle: String, eventDate: LocalDate, eventTime: LocalTime?): Boolean {
    if (itemDate != eventDate || !kindsFit(kind, type)) return false
    if (itemTime != null && eventTime != null && abs(itemTime.toNanosecondOfDay() - eventTime.toNanosecondOfDay()) > TIME_APART.inWholeNanoseconds) return false
    return titlesMatch(itemTitle, eventTitle)
  }

  fun isSame(item: MatchItem, event: MatchEvent) = isSame(item.kind, item.title, item.date, item.time, event.type, event.title, event.date, event.time)

  fun titlesMatch(first: String, second: String): Boolean {
    val a = words(first)
    val b = words(second)
    if (a.isEmpty() || b.isEmpty()) return false
    val joinedA = a.joinToString(" ")
    val joinedB = b.joinToString(" ")
    if (" $joinedA ".contains(" $joinedB ") || " $joinedB ".contains(" $joinedA ")) return true
    val distinctA = a.distinct()
    val shared = distinctA.count { it in b }
    return shared >= WORD_OVERLAP * max(distinctA.size, b.distinct().size)
  }

  /** The title lowercased, without a [COURSE] suffix, punctuation or the skipped little words. */
  fun words(title: String): List<String> = EventGuesser.tokens(guesser.splitGroup(title).first).filter { it !in SKIPPED }

  /**
   * Pairs open items with events, as the PC's MatchTypedItems: events in [events] order, each taking the first item
   * not taken yet that is the same. Returns event id to item id.
   */
  fun match(items: List<MatchItem>, events: List<MatchEvent>): Map<Long, Long> {
    val taken = mutableSetOf<Long>()
    val pairs = LinkedHashMap<Long, Long>()
    for (event in events) {
      val item = items.firstOrNull { it.id !in taken && isSame(it, event) } ?: continue
      taken += item.id
      pairs[event.id] = item.id
    }
    return pairs
  }

  companion object {
    const val WORD_OVERLAP = 0.6
    val TIME_APART: Duration = 60.minutes
    private val SKIPPED = setOf("the", "a", "my", "due", "for")

    /** A typed item from this many days back can still be matched to a calendar event. */
    const val MATCH_DAYS_BACK = 30

    fun kindsFit(kind: ItemKind, type: EventType): Boolean =
      when (kind) {
        ItemKind.Deadline, ItemKind.Task -> type == EventType.Deadline
        ItemKind.Exam -> type == EventType.Exam
        ItemKind.Event, ItemKind.Reminder -> type == EventType.Class || type == EventType.Appointment || type == EventType.Event || type == EventType.Shift
        else -> false
      }
  }
}
