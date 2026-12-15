package io.github.dl4p1n.waypoint.budget

import kotlin.time.Instant
import io.github.dl4p1n.waypoint.core.time.plusHours
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.format.alternativeParsing
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlinx.datetime.minus
import kotlinx.datetime.offsetAt
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

// The budget's own steps on kotlinx-datetime values, named as java.time names them (beside core.time's), so the
// shared budget reads line for line as the Android app's does. Each behaves as its java.time namesake.

/** Before any date the budget holds, for "from the start" (java.time's LocalDate.MIN, for comparing only). */
internal val EARLIEST_DAY: LocalDate = LocalDate(1, 1, 1)

/** After any date the budget holds (java.time's LocalDate.MAX, for comparing only). */
internal val LATEST_DAY: LocalDate = LocalDate(9999, 12, 31)

/** After any moment the budget holds, for sorting timeless things last (LocalDateTime.MAX). */
internal val LATEST_MOMENT: LocalDateTime = LocalDateTime(LATEST_DAY, LocalTime(23, 59, 59, 999_999_999))

/** LocalDate.toEpochDay(): days since 1970-01-01. */
internal fun LocalDate.toEpochDay(): Long = toEpochDays()

/** The same month on another day. Like java.time, a day the month doesn't have throws. */
internal fun LocalDate.withDayOfMonth(day: Int): LocalDate = LocalDate(year, month, day)

/** Months later, landing on the month's last day when it's shorter, as java.time does. */
internal fun LocalDate.plusMonths(months: Long): LocalDate = plus(months, DateTimeUnit.MONTH)

internal fun LocalDate.minusMonths(months: Long): LocalDate = minus(months, DateTimeUnit.MONTH)

internal fun LocalDate.atStartOfDay(): LocalDateTime = LocalDateTime(this, LocalTime(0, 0))

internal fun LocalDateTime.plusDays(days: Long): LocalDateTime = LocalDateTime(date.plus(days, DateTimeUnit.DAY), time)

/** ZonedDateTime.of(this, zone): a time in a gap moves forward by the gap, one in an overlap takes the earlier. */
internal fun LocalDateTime.atZone(zone: TimeZone): Instant = toInstant(zone)

internal fun Instant.wallTimeIn(zone: TimeZone): LocalDateTime = toLocalDateTime(zone)

/**
 * The moment as .NET's round-trip "o" form writes a DateTimeOffset, which the PC keeps: seven places of seconds and
 * the zone's offset then, such as "2026-12-08T09:15:00.0000000-06:00" (java.time's "yyyy-MM-dd'T'HH:mm:ss.SSSSSSSxxx").
 */
internal fun roundTripMoment(at: LocalDateTime, zone: TimeZone): String {
  val instant = at.toInstant(zone)
  val local = instant.toLocalDateTime(zone)
  val offsetSeconds = zone.offsetAt(instant).totalSeconds
  val sign = if (offsetSeconds < 0) "-" else "+"
  val abs = kotlin.math.abs(offsetSeconds)
  fun two(value: Int) = value.toString().padStart(2, '0')
  val fraction = (local.nanosecond / 100).toString().padStart(7, '0')
  return "${local.year.toString().padStart(4, '0')}-${two(local.month.ordinal + 1)}-${two(local.day)}T${two(local.hour)}:${two(local.minute)}:${two(local.second)}" +
    ".$fraction$sign${two(abs / 3600)}:${two(abs / 60 % 60)}"
}

/** "yyyy-MM-dd'T'HH:mm:ss": the wall time, to the second. */
internal fun wallMoment(at: LocalDateTime): String {
  fun two(value: Int) = value.toString().padStart(2, '0')
  return "${at.year.toString().padStart(4, '0')}-${two(at.month.ordinal + 1)}-${two(at.day)}T${two(at.hour)}:${two(at.minute)}:${two(at.second)}"
}

/** A new random id, as UUID.randomUUID().toString() writes it. */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun randomUid(): String = kotlin.uuid.Uuid.random().toString()

internal fun LocalDateTime.minusDays(days: Long): LocalDateTime = plusDays(-days)

internal fun LocalDateTime.minusHours(hours: Long): LocalDateTime = plusHours(-hours)

/** OffsetDateTime.parse's ISO form: seconds and their fraction optional, then Z or an offset such as -06:00. */
private val offsetMomentFormat =
  DateTimeComponents.Format {
    date(LocalDate.Formats.ISO)
    alternativeParsing({ char('t') }) { char('T') }
    hour()
    char(':')
    minute()
    optional {
      char(':')
      second()
      optional {
        char('.')
        secondFraction(1, 9)
      }
    }
    offset(UtcOffset.Formats.ISO)
  }

/** A moment with its offset, as OffsetDateTime.parse reads one ("2026-12-08T09:15:00.0000000-06:00"), or null. */
internal fun parseOffsetMoment(text: String): Instant? = runCatching { offsetMomentFormat.parse(text).toInstantUsingOffset() }.getOrNull()
