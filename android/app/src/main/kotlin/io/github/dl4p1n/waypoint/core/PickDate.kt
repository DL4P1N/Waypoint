package io.github.dl4p1n.waypoint.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** The PC's Pick a date window: a month to tap a day in, the usual days one tap away, and an optional time. */
object PickDate {
  const val TITLE = "Pick a date"
  const val MOVE = "Move"
  const val CHOOSE = "Choose"
  const val TIME_HINT = "Time, optional (5:30 PM)"
  const val TIME_PROBLEM = "Try a time like 5:30 PM."
  const val PREVIOUS_MONTH = "Previous month"
  const val NEXT_MONTH = "Next month"
  val DAY_NAMES = listOf("Su", "Mo", "Tu", "We", "Th", "Fr", "Sa")

  /** "3 items", the picker's heading when several rows move together. */
  fun severalTitle(count: Int) = "$count items"

  /** Today, tomorrow, the coming Saturday (today, on a weekend), and next Monday. */
  fun quickDates(today: LocalDate): List<Pair<String, LocalDate>> {
    val weekend = if (today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY) today else today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
    val monday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
    return listOf("Today" to today, "Tomorrow" to today.plusDays(1), "This weekend" to weekend, "Next week" to monday)
  }

  /** Six weeks of days, Sunday first, covering the month. */
  fun monthGrid(month: YearMonth): List<LocalDate> {
    val first = month.atDay(1)
    val start = first.minusDays((first.dayOfWeek.value % 7).toLong())
    return (0 until 42).map { start.plusDays(it.toLong()) }
  }

  private val monthLabel = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
  private val dayName = DateTimeFormatter.ofPattern("MMMM d", Locale.US)

  fun monthLabel(month: YearMonth): String = monthLabel.format(month)

  /** What TalkBack says for a day: "December 8". */
  fun dayName(date: LocalDate): String = dayName.format(date)

  private val timeFormats = listOf("h:mm a", "h:mma", "h a", "ha", "H:mm").map { DateTimeFormatter.ofPattern(it, Locale.US) }

  fun showTime(time: LocalTime?): String = time?.let(Formats::time) ?: ""

  /**
   * Reads the time box: "5:30 PM", "5:30pm", "5 PM", "5pm" or "17:30". Blank is no time. Returns null and [ok] false
   * when it can't be read.
   */
  fun readTime(text: String): TimeReading {
    val clean = text.trim().uppercase(Locale.US)
    if (clean.isEmpty()) return TimeReading(null, ok = true)
    for (format in timeFormats) {
      try {
        return TimeReading(LocalTime.parse(clean, format), ok = true)
      } catch (_: DateTimeParseException) {
        // Try the next way of writing it.
      }
    }
    return TimeReading(null, ok = false)
  }

  data class TimeReading(val time: LocalTime?, val ok: Boolean)
}
