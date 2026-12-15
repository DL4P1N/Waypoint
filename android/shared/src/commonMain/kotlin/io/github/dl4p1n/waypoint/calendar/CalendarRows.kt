package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

/*
 * The shared calendar rows (data/calendar/CalendarEntities.kt) as both phones read them, with kotlinx-datetime: the
 * Android app's data/calendar/CalendarMappers.kt, ported. The rows keep text: UTC instants, "yyyy-MM-dd" dates and
 * "HH:mm" times. Calendar rows reach the iPhone from the PC through sync; nothing here reads a link.
 */

private fun eventType(name: String?): EventType? = EventType.entries.firstOrNull { it.name == name }

/** "Monday" (the PC's DayOfWeek names), in any case, or null. */
private fun dayOfWeek(name: String): DayOfWeek? = (1..7).map { DayOfWeek(it) }.firstOrNull { it.name.equals(name, ignoreCase = true) }

fun CalendarEntity.toInfo() = CalendarInfo(id, uid, name, host, eventType(usually), travelMinutes, reminders, leaveAlerts, position)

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
    type = eventType(type) ?: EventType.Event,
    done = done,
    guess = eventType(guess) ?: EventType.Event,
    confidence = confidence,
    typeSource = TypeSource.entries.firstOrNull { it.name.equals(typeSource, ignoreCase = true) } ?: TypeSource.Guess,
    hidden = hidden,
    matchedItemId = matchedItemId?.takeIf { matchSource == OccurrenceEntity.MATCH_AUTO },
  )

/**
 * The entry, with the row's id as its id, or null when a value from another device can't be read. A work shift never
 * gets Time to leave.
 */
fun RegularEntryEntity.toEntry(): ScheduleEntry? =
  runCatching {
      val type = eventType(type)!!
      ScheduleEntry(
        id = id.toString(),
        name = name,
        type = type,
        days = days.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { dayOfWeek(it)!! }.toSet(),
        start = StoredForms.readTime(startTime)!!,
        end = StoredForms.readTime(endTime)!!,
        place = place,
        travelMinutes = travelMinutes,
        leaveAlerts = leaveAlerts && type != EventType.Shift,
        planNight = planNight,
        startsOn = startsOn?.let(LocalDate::parse),
        endsOn = endsOn?.let(LocalDate::parse),
        skipDates = skipDates.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(LocalDate::parse).toSet(),
      )
    }
    .getOrNull()
