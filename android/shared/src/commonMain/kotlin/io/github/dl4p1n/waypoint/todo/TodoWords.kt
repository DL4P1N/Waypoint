package io.github.dl4p1n.waypoint.todo

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/**
 * The words on To do, as the Android app and the PC say them, with dates and times written in US English the way
 * the Android app's Formats does ("Tuesday, December 8", "Sun, Nov 8", "2:30 PM"), without java.time.
 */
object TodoWords {
  /** The page's title, the PC's "Up next". */
  const val UP_NEXT = "Up next"

  /** The To do page's big title, as on the PC. */
  const val PAGE_TITLE = "To do"
  const val SCHEDULED = "Scheduled"
  const val TO_DO = "To do"
  const val CAPTURE_HINT = "What's on your mind?"
  const val EMPTY = "Nothing on To do yet. Type anything in the box below."
  const val UNDO = "Undo"

  private val months = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

  /** "Tuesday". */
  fun weekday(date: LocalDate): String = date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }

  /** "Sun, Nov 8". */
  fun day(date: LocalDate): String = "${weekday(date).take(3)}, ${months[date.month.ordinal].take(3)} ${date.day}"

  /** "Friday, Nov 14", where several rows moved to. */
  fun longDay(date: LocalDate): String = "${weekday(date)}, ${months[date.month.ordinal].take(3)} ${date.day}"

  /** The date at the top of the page, as in the PC's top bar: "Tuesday, December 8". */
  fun topDate(date: LocalDate): String = "${weekday(date)}, ${months[date.month.ordinal]} ${date.day}"

  /** "2:30 PM", "12:00 AM". */
  fun time(time: LocalTime): String {
    val hour = if (time.hour % 12 == 0) 12 else time.hour % 12
    return "$hour:${time.minute.toString().padStart(2, '0')} ${if (time.hour < 12) "AM" else "PM"}"
  }

  /**
   * A stored repeat ("Week/2/", the PC's Unit/Interval/DayOfMonth) as the row says it: "Every week", "Every 2 weeks".
   * Null for none, or one this phone can't read.
   */
  fun repeatLabel(stored: String?): String? {
    if (stored.isNullOrBlank()) return null
    val parts = stored.split('/')
    val unit = parts[0].lowercase().takeIf { it in setOf("day", "week", "month") } ?: return null
    val interval = parts.getOrNull(1)?.toIntOrNull() ?: 1
    return if (interval > 1) "Every $interval ${unit}s" else "Every $unit"
  }

  fun markedDone(title: String) = "Marked $title done"

  fun reopened(title: String) = "$title is back on the list"

  fun deleted(title: String) = "Deleted $title"

  fun renamed(title: String) = "Renamed to $title"

  /** After Copy title, as Android's Messages.copied. */
  fun copied(title: String) = "Copied $title"

  /** After the Edit form saves an item. */
  fun saved(title: String) = "Saved $title"

  fun noMoreReminders(title: String) = "No more reminders for $title"

  /** "Moved Pay rent to Fri, Nov 14", with the time when it has one. */
  fun moved(title: String, date: LocalDate, time: LocalTime?) = "Moved $title to ${day(date)}${time?.let { " " + time(it) } ?: ""}"

  const val NO_MATCHES = "Nothing matches that search."

  fun nothingFor(filter: String) = "Nothing for $filter."

  /** "2 selected", over the rows while several are being picked. */
  fun selected(count: Int) = "$count selected"

  /** What the empty page says: a search, a filter (by its name), or nothing at all yet. */
  fun empty(search: String, filter: String?, nothingYet: String = EMPTY): String =
    when {
      search.isNotBlank() -> NO_MATCHES
      filter != null -> nothingFor(filter)
      else -> nothingYet
    }
}
