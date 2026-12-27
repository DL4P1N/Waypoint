package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/**
 * A regular schedule entry that a calendar also has counts once: every case in
 * shared/calendar/tests/schedule-vectors.json, as the PC runs them (ScheduleVectorTests.cs). A case's events are
 * stored occurrences, each in a calendar with its own way there, so they're read as the phones read them.
 */
class ScheduleVectorsTest {
  @Test
  fun the_file_is_well_formed() {
    assertEquals(1, file.version)
    assertTrue(file.cases.size >= 20, "The shared file should hold at least 20 cases, has ${file.cases.size}")
    assertEquals(file.cases.size, file.cases.map { it.id }.toSet().size)
  }

  @Test
  fun each_day_has_what_the_case_expects() {
    val failures = file.cases.mapNotNull { case -> runCatching { check(case) }.exceptionOrNull()?.let { "${case.id}: ${it.message}" } }
    assertEquals(emptyList(), failures)
  }

  private fun check(case: ScheduleCase) {
    val zone = TimeZone.of(file.timeZone)
    val entries =
      case.entries.map {
        ScheduleEntry(
          id = it.id.toString(), name = it.name, type = EventType.valueOf(it.type), days = it.days.map { day -> DayOfWeek.valueOf(day.uppercase()) }.toSet(),
          start = LocalTime.parse(it.start), end = LocalTime.parse(it.end), place = it.place, travelMinutes = it.travelMinutes, leaveAlerts = it.leaveAlerts, planNight = it.planNight,
          skipDates = case.noClassDates.map { day -> LocalDate.parse(day) }.toSet(),
        )
      }
    val occurrences =
      case.events.map {
        val start = LocalDateTime.parse(it.start)
        StoredOccurrence(
          id = it.id, calendarId = if (it.series == null) it.id else case.events.first { first -> first.series == it.series }.id, eventUid = it.series ?: "made-up-${it.id}", occurrence = it.original?.replace("-", "")?.replace(":", "").orEmpty(), title = it.title, group = it.group, allDay = false,
          start = start.toInstant(zone), end = LocalDateTime.parse(it.end).toInstant(zone), date = start.date, endDate = null,
          location = it.place, repeats = false, type = EventType.valueOf(it.type), done = it.done,
        )
      }
    val calendars = case.events.associate { it.id to CalendarInfo(it.id, "c${it.id}", "Made-up calendar", "calendar.example.com", travelMinutes = it.calendarTravelMinutes, leaveAlerts = it.calendarLeaveAlerts) }
    val commitments = Commitments.of(entries, occurrences, calendars, zone, SharedFiles.rules.courseCode.pattern.toRegex())

    for (day in case.days) {
      // What the regular schedule gives that day: an entry as typed, or the event that stands in for it.
      val actual =
        commitments.on(LocalDate.parse(day.date)).filter { it.source == CommitmentSource.Regular || it.entryId != null }.map { c ->
          ExpectedThing(
            entry = (c.entryId ?: c.ref).toLong(),
            event = if (c.entryId != null) c.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLong() else null,
            title = c.title,
            start = clock(c.start.toLocalDateTime(zone).time),
            end = clock(c.end.toLocalDateTime(zone).time),
            place = c.place?.takeIf { it.isNotEmpty() },
            type = c.type.name,
            leaveMinutes = if (TimeToLeave.eligible(c)) (c.start - c.leaveBy!!).inWholeMinutes.toInt() else 0,
            planNight = c.planNight,
          )
        }
      assertEquals(day.expect, actual, "${day.date}: ${case.note}")
    }
  }

  private fun clock(time: LocalTime) = "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"

  @Serializable private data class ScheduleVectorFile(val version: Int, val timeZone: String, val note: String, val cases: List<ScheduleCase>)

  @Serializable private data class ScheduleCase(val id: String, val note: String, val entries: List<VectorEntry>, val events: List<VectorEvent>, val days: List<VectorDay>, val noClassDates: List<String> = emptyList())

  @Serializable
  private data class VectorEntry(
    val id: Long,
    val name: String,
    val type: String,
    val days: List<String>,
    val start: String,
    val end: String,
    val place: String?,
    val travelMinutes: Int,
    val leaveAlerts: Boolean,
    val planNight: Boolean,
  )

  @Serializable
  private data class VectorEvent(
    val id: Long,
    val title: String,
    val group: String?,
    val place: String?,
    val type: String,
    val start: String,
    val end: String,
    val calendarTravelMinutes: Int,
    val calendarLeaveAlerts: Boolean,
    val series: String? = null,
    /** When the series first had this occurrence, local; the stored key is the same written as 20261207T090000. */
    val original: String? = null,
    /** The user checked it off. */
    val done: Boolean = false,
  )

  @Serializable private data class VectorDay(val date: String, val expect: List<ExpectedThing>)

  @Serializable
  private data class ExpectedThing(
    val entry: Long,
    val event: Long?,
    val title: String,
    val start: String,
    val end: String,
    val place: String?,
    val type: String,
    val leaveMinutes: Int,
    val planNight: Boolean,
  )

  private companion object {
    val file: ScheduleVectorFile by lazy { SharedFiles.json.decodeFromString(ScheduleVectorFile.serializer(), SharedFiles.text("tests/schedule-vectors.json")) }
  }
}
