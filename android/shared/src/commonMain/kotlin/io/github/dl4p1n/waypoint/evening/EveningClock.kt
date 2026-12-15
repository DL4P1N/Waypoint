package io.github.dl4p1n.waypoint.evening

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration

// The words the evening code says times and days in, as java.time's US patterns did on the Android app ("h:mm a",
// "EEE", "EEEE", "MMM d"), and the few time steps it needs beyond core.time's.

internal object EveningClock {
  private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

  /** "9:30 PM", "12:00 AM": h:mm a. */
  fun clock(time: LocalTime): String {
    val hour = if (time.hour % 12 == 0) 12 else time.hour % 12
    return "$hour:${time.minute.toString().padStart(2, '0')} ${if (time.hour < 12) "AM" else "PM"}"
  }

  fun clock(moment: LocalDateTime): String = clock(moment.time)

  /** "Monday": EEEE. */
  fun dayName(day: DayOfWeek): String = day.name.lowercase().replaceFirstChar { it.uppercase() }

  /** "Mon": EEE. */
  fun shortDayName(day: DayOfWeek): String = dayName(day).take(3)

  /** "Dec 7": MMM d. */
  fun monthDay(date: LocalDate): String = "${months[date.month.ordinal]} ${date.day}"

  /** "Mon, Dec 7": EEE, MMM d. */
  fun shortDay(date: LocalDate): String = "${shortDayName(date.dayOfWeek)}, ${monthDay(date)}"

  /** "Monday, Dec 7": EEEE, MMM d. */
  fun longDay(date: LocalDate): String = "${dayName(date.dayOfWeek)}, ${monthDay(date)}"
}

internal val NOON: LocalTime = LocalTime(12, 0)

/** LocalTime.plusHours, wrapping past midnight. */
internal fun LocalTime.plusHours(hours: Int): LocalTime = LocalTime(((hour + hours) % 24 + 24) % 24, minute, second, nanosecond)

/** Duration.between(this, other), on the wall clock. */
internal fun LocalDateTime.until(other: LocalDateTime): Duration = other.toInstant(TimeZone.UTC) - toInstant(TimeZone.UTC)

/** A moment read in a zone, as ZonedDateTime.withZoneSameInstant(zone).toLocalDateTime(). */
internal fun kotlin.time.Instant.wallIn(zone: TimeZone): LocalDateTime = toLocalDateTime(zone)
