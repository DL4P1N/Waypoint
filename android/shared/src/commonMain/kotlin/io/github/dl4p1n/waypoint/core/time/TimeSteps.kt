package io.github.dl4p1n.waypoint.core.time

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.yearMonth

// Small steps on kotlinx-datetime values, named as java.time names them, so the shared code reads as it did on the
// phone before it moved. They behave as java.time does: kotlinx-datetime moves a time in a gap forward by the gap and
// takes the earlier of two times in an overlap, as ZonedDateTime.of does.

internal fun LocalDate.plusDays(days: Long): LocalDate = plus(days, DateTimeUnit.DAY)

internal fun LocalDate.minusDays(days: Long): LocalDate = minus(days, DateTimeUnit.DAY)

internal fun LocalDate.plusWeeks(weeks: Long): LocalDate = plus(weeks, DateTimeUnit.WEEK)

internal fun LocalDate.isAfter(other: LocalDate): Boolean = this > other

internal fun LocalDate.isBefore(other: LocalDate): Boolean = this < other

internal val LocalDate.monthValue: Int get() = month.number

internal fun LocalDate.lengthOfMonth(): Int = yearMonth.numberOfDays

/** ChronoUnit.DAYS.between(this, other). */
internal fun LocalDate.daysTo(other: LocalDate): Long = daysUntil(other).toLong()

/** The start of the day in [zone]: midnight, or the first moment after a gap that skips it. */
internal fun LocalDate.startIn(zone: TimeZone): Instant = atStartOfDayIn(zone)

internal val YearMonth.monthValue: Int get() = month.number

internal fun YearMonth.plusMonths(months: Long): YearMonth = plus(months, DateTimeUnit.MONTH)

internal fun YearMonth.atDay(day: Int): LocalDate = LocalDate(year, month, day)

internal fun YearMonth.lengthOfMonth(): Int = numberOfDays

internal fun LocalDate.plusMonths(months: Long): LocalDate = plus(months, DateTimeUnit.MONTH)

internal fun LocalDate.plusYears(years: Long): LocalDate = plus(years, DateTimeUnit.YEAR)

/** LocalDateTime.plusMinutes: the wall clock moved on, with no zone, so no gap or overlap comes into it. */
internal fun LocalDateTime.plusMinutes(minutes: Long): LocalDateTime = (toInstant(TimeZone.UTC) + minutes.minutes).toLocalDateTime(TimeZone.UTC)

internal fun LocalDateTime.minusMinutes(minutes: Long): LocalDateTime = plusMinutes(-minutes)

internal fun LocalDateTime.plusSeconds(seconds: Long): LocalDateTime = (toInstant(TimeZone.UTC) + seconds.seconds).toLocalDateTime(TimeZone.UTC)

internal fun LocalDateTime.plusHours(hours: Long): LocalDateTime = plusMinutes(hours * 60)

internal fun LocalDateTime.isAfter(other: LocalDateTime): Boolean = this > other

internal fun LocalDateTime.isBefore(other: LocalDateTime): Boolean = this < other

internal fun Instant.isAfter(other: Instant): Boolean = this > other

internal fun Instant.isBefore(other: Instant): Boolean = this < other

/** ZonedDateTime.of(this, zone).toInstant(). */
internal fun LocalDateTime.inZone(zone: TimeZone): Instant = toInstant(zone)

internal fun Instant.localIn(zone: TimeZone): LocalDateTime = toLocalDateTime(zone)

/**
 * A moment and the zone it's read in, the part of java.time's ZonedDateTime the shared code uses: its wall time,
 * hour, minute and date.
 */
data class ZonedTime(val instant: Instant, val zone: TimeZone) {
  val local: LocalDateTime get() = instant.toLocalDateTime(zone)
  val hour: Int get() = local.hour
  val minute: Int get() = local.minute
  val date: LocalDate get() = local.date

  /** ZonedDateTime.plusDays: the same wall time [days] later, keeping this offset when it's still valid. */
  fun plusDays(days: Long): ZonedTime = ZonedTime(instant.plus(days, DateTimeUnit.DAY, zone), zone)

  companion object {
    /** ZonedDateTime.of: a wall time in a zone, moved forward through a gap and the earlier of two in an overlap. */
    fun of(local: LocalDateTime, zone: TimeZone): ZonedTime = ZonedTime(local.toInstant(zone), zone)

    /** LocalDate.atStartOfDay(zone). */
    fun startOfDay(date: LocalDate, zone: TimeZone): ZonedTime = ZonedTime(date.atStartOfDayIn(zone), zone)
  }
}
