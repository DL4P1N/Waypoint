package io.github.dl4p1n.waypoint.data.calendar

import io.github.dl4p1n.waypoint.core.calendar.FetchState
import kotlinx.datetime.DayOfWeek
import java.time.Instant
import kotlinx.datetime.LocalDate

/*
 * The Android-only side of the shared calendar rows (CalendarEntities.kt in the shared module): how a link was last
 * read, and the regular schedule's text forms. The rows themselves are read by the shared calendar/CalendarRows.kt
 * (toInfo, toStored, toEntry). The rows keep text: UTC instants, "yyyy-MM-dd" dates and "HH:mm" times.
 */

fun CalendarReadEntity.toState() =
  FetchState(etag, lastModified, bodyHash, checkedAt?.let(Instant::parse), contentChangedAt?.let(Instant::parse), lastError, failures, nextTryAt?.let(Instant::parse))

fun CalendarReadEntity.Companion.of(calendarId: Long, state: FetchState, found: Int, partial: Boolean, triedAt: Instant) =
  CalendarReadEntity(
    calendarId,
    state.etag,
    state.lastModified,
    state.bodyHash,
    state.checkedAt?.toString(),
    state.changedAt?.toString(),
    state.lastError,
    state.failures,
    state.nextTryAt?.toString(),
    found,
    partial,
    triedAt.toString(),
  )

/** "Monday,Wednesday", in the PC's DayOfWeek names. */
fun RegularEntryEntity.Companion.days(days: Set<DayOfWeek>): String = days.sorted().joinToString(",") { it.name.lowercase().replaceFirstChar(Char::uppercase) }

fun RegularEntryEntity.Companion.skip(dates: Set<LocalDate>): String? = dates.sorted().joinToString(",").ifEmpty { null }
