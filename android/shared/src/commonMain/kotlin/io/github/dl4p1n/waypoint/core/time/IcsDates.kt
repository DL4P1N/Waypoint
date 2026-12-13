package io.github.dl4p1n.waypoint.core.time

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.YearMonth

/**
 * iCalendar's basic date forms, yyyyMMdd and yyyyMMddTHHmmss, read and written as java.time's DateTimeFormatter
 * ("uuuuMMdd" and "uuuuMMdd'T'HHmmss", in its default smart mode) did: a day past the month's end becomes its last
 * day, and 24:00:00 is midnight at the end of the day. IcsDatesTest on the JVM checks it against java.time itself.
 */
object IcsDates {
  /** yyyyMMdd, or null when it isn't a date. */
  fun parseDate(text: String): LocalDate? {
    if (text.length != 8 || !text.all { it in '0'..'9' }) return null
    return date(text.substring(0, 4).toInt(), text.substring(4, 6).toInt(), text.substring(6, 8).toInt())
  }

  /** yyyyMMddTHHmmss, or null when it isn't a date and time. */
  fun parseDateTime(text: String): LocalDateTime? {
    if (text.length != 15 || text[8] != 'T') return null
    val digits = text.substring(0, 8) + text.substring(9)
    if (!digits.all { it in '0'..'9' }) return null
    val date = date(digits.substring(0, 4).toInt(), digits.substring(4, 6).toInt(), digits.substring(6, 8).toInt()) ?: return null
    val hour = digits.substring(8, 10).toInt()
    val minute = digits.substring(10, 12).toInt()
    val second = digits.substring(12, 14).toInt()
    if (minute > 59 || second > 59) return null
    if (hour == 24 && minute == 0 && second == 0) return LocalDateTime(date.plusDays(1), LocalTime(0, 0))
    if (hour > 23) return null
    return LocalDateTime(date, LocalTime(hour, minute, second))
  }

  fun formatDate(date: LocalDate): String = year(date.year) + two(date.monthValue) + two(date.day)

  fun formatDateTime(time: LocalDateTime): String =
    formatDate(time.date) + "T" + two(time.hour) + two(time.minute) + two(time.second)

  private fun date(year: Int, month: Int, day: Int): LocalDate? {
    if (month !in 1..12 || day !in 1..31) return null
    return LocalDate(year, month, minOf(day, YearMonth(year, month).numberOfDays))
  }

  private fun two(value: Int) = value.toString().padStart(2, '0')

  /** As "uuuu" writes a year: at least four digits, and a sign past 9999. */
  private fun year(value: Int) =
    when {
      value > 9999 -> "+$value"
      value < 0 -> "-" + (-value).toString().padStart(4, '0')
      else -> value.toString().padStart(4, '0')
    }
}
