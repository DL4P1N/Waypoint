package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dates and times written the way the PC writes them: "Fri, Nov 14" and "3:30 PM". Stored values use the PC's
 * database forms: "2026-11-14", "15:30" and "2026-11-14T15:30:00", all in local time.
 */
object Formats {
  private val day = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
  private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.US)
  private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
  private val storedTime = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
  private val storedMoment = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

  fun day(date: LocalDate): String = day.format(date)

  fun weekday(date: LocalDate): String = weekday.format(date)

  fun time(time: LocalTime): String = clock.format(time)

  fun storeDate(date: LocalDate?): String? = date?.toString()

  fun readDate(text: String?): LocalDate? = text?.let(LocalDate::parse)

  fun storeTime(time: LocalTime?): String? = time?.let(storedTime::format)

  fun readTime(text: String?): LocalTime? = text?.let { LocalTime.parse(it, storedTime) }

  fun storeMoment(moment: LocalDateTime?): String? = moment?.withNano(0)?.let(storedMoment::format)

  fun readMoment(text: String?): LocalDateTime? = text?.let { LocalDateTime.parse(it, storedMoment) }
}
