package io.github.dl4p1n.waypoint.core.calendar

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A calendar event shown as typed item [itemId] whose date moved from [from] to [to] in a read of [calendar]. */
data class DateChange(val itemId: Long, val calendar: String, val from: LocalDate, val to: LocalDate)

/** The typed item as following reads it. */
data class FollowItemState(val id: Long, val title: String, val dueDate: LocalDate?, val done: Boolean, val canceled: Boolean, val recurring: Boolean)

/** A typed item moved with its calendar event, which Undo puts back on [from]. */
data class FollowedItem(val itemId: Long, val title: String, val from: LocalDate, val to: LocalDate, val calendar: String)

/**
 * A typed item that stands in for a calendar event follows it when the calendar moves its date (docs/general-calendar
 * -plan.md 2.5), with an undo bar: "Moved Paper 2 to Friday, as {calendar} says." The PC's CalendarFollow says the same.
 */
object CalendarFollow {
  /** To do's quiet line when the calendars have nothing in the next [WEEK_DAYS] days. */
  const val NOTHING_AHEAD = "Nothing from your calendars in the next 7 days."

  const val WEEK_DAYS = 7L

  private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.US)
  private val date = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

  /**
   * The items that follow: open, not repeating, and still on the event's old date, so the user never moved them. An
   * item follows once, with its first change.
   */
  fun follows(changes: List<DateChange>, items: Map<Long, FollowItemState>): List<FollowedItem> {
    val seen = mutableSetOf<Long>()
    return changes.mapNotNull { change ->
      val item = items[change.itemId] ?: return@mapNotNull null
      if (item.done || item.canceled || item.recurring || item.dueDate != change.from || change.from == change.to || !seen.add(item.id)) null
      else FollowedItem(item.id, item.title, change.from, change.to, change.calendar)
    }
  }

  /** "today", "tomorrow", "Friday" within the week, else "Fri, Dec 18". */
  fun day(day: LocalDate, today: LocalDate): String =
    when (val ahead = ChronoUnit.DAYS.between(today, day)) {
      0L -> "today"
      1L -> "tomorrow"
      in 2L..6L -> weekday.format(day)
      else -> date.format(day)
    }

  fun message(follows: List<FollowedItem>, today: LocalDate): String =
    if (follows.size == 1) follows[0].let { "Moved ${it.title} to ${day(it.to, today)}, as ${it.calendar} says." }
    else "Moved ${follows.size} items to new days, as your calendars say."

  /**
   * Whether To do says [NOTHING_AHEAD]: at least one calendar has been read on this phone, and nothing in a calendar
   * (each a start date and the day after its last, or null for one day) touches today to six days on.
   */
  fun quietWeek(readCalendars: Int, spans: List<Pair<LocalDate, LocalDate?>>, today: LocalDate): Boolean {
    if (readCalendars <= 0) return false
    val last = today.plusDays(WEEK_DAYS - 1)
    return spans.none { (start, end) -> !start.isAfter(last) && !(end?.minusDays(1)?.takeIf { it.isAfter(start) } ?: start).isBefore(today) }
  }
}
