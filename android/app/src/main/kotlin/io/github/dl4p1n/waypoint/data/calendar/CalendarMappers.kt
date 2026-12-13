package io.github.dl4p1n.waypoint.data.calendar

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.FetchState
import io.github.dl4p1n.waypoint.core.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

/*
 * The shared calendar rows (CalendarEntities.kt in the shared module) as the Android app reads them, with java.time.
 * The rows keep text: UTC instants, "yyyy-MM-dd" dates and "HH:mm" times.
 */

fun CalendarEntity.toInfo() =
  CalendarInfo(id, uid, name, host, usually?.let { runCatching { EventType.valueOf(it) }.getOrNull() }, travelMinutes, reminders, leaveAlerts, position)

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

fun OccurrenceEntity.toStored() =
  StoredOccurrence(
    id = id,
    calendarId = calendarId,
    eventUid = eventUid,
    occurrence = occurrence,
    title = title,
    group = group,
    allDay = allDay,
    start = startAt?.let(Instant::parse),
    end = endAt?.let(Instant::parse),
    date = LocalDate.parse(date),
    endDate = endDate?.let(LocalDate::parse),
    location = location,
    repeats = repeats,
    type = runCatching { EventType.valueOf(type) }.getOrDefault(EventType.Event),
    done = done,
    guess = runCatching { EventType.valueOf(guess) }.getOrDefault(EventType.Event),
    confidence = confidence,
    typeSource = TypeSource.entries.firstOrNull { it.name.equals(typeSource, ignoreCase = true) } ?: TypeSource.Guess,
    hidden = hidden,
    matchedItemId = matchedItemId?.takeIf { matchSource == OccurrenceEntity.MATCH_AUTO },
  )

/** The entry, or null when a value from another device can't be read. */
fun RegularEntryEntity.toEntry(): ScheduleEntry? =
  runCatching {
      ScheduleEntry(
        id = id.toString(),
        name = name,
        type = EventType.valueOf(type),
        days = days.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { DayOfWeek.valueOf(it.uppercase()) }.toSet(),
        start = Formats.readTime(startTime)!!,
        end = Formats.readTime(endTime)!!,
        place = place,
        travelMinutes = travelMinutes,
        leaveAlerts = leaveAlerts && EventType.valueOf(type) != EventType.Shift,
        planNight = planNight,
        startsOn = startsOn?.let(LocalDate::parse),
        endsOn = endsOn?.let(LocalDate::parse),
        skipDates = skipDates.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(LocalDate::parse).toSet(),
      )
    }
    .getOrNull()

/** "Monday,Wednesday", in the PC's DayOfWeek names. */
fun RegularEntryEntity.Companion.days(days: Set<DayOfWeek>): String = days.sorted().joinToString(",") { it.name.lowercase().replaceFirstChar(Char::uppercase) }

fun RegularEntryEntity.Companion.skip(dates: Set<LocalDate>): String? = dates.sorted().joinToString(",").ifEmpty { null }
