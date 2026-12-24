package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * Bedtime from the schedule on the shared database, as the iPhone opens it: the regular schedule and the calendar rows
 * sync brought from the PC set the morning and the briefing's classes. Made-up data; Dec 7 2026 is a Monday, and the
 * phone is in Chicago, where the stored instants are UTC.
 */
class StoredEveningCalendarTest {
  private val zone = TimeZone.of("America/Chicago")
  private val now = LocalDateTime(2026, 12, 7, 12, 0)

  @Test
  fun the_course_code_is_the_shared_rules_one() {
    assertEquals(SharedFiles.rules.courseCode.pattern, StoredEveningCalendar.COURSE_CODE)
  }

  @Test
  fun the_regular_schedule_and_the_calendar_set_the_morning() = withDb { db ->
    fill(db)
    val calendar = StoredEveningCalendar(db)

    // Tuesday: the regular class at 8:00, travel included.
    val tuesday = calendar.firstMorning(LocalDate(2026, 12, 8), zone)
    assertEquals(MorningCommitment(LocalDateTime(2026, 12, 8, 8, 0), "Made-up CS 101", 10), tuesday)
    // Wednesday: the calendar's class at 9:00 Chicago time; the evening errand doesn't plan the night.
    assertEquals(MorningCommitment(LocalDateTime(2026, 12, 9, 9, 0), "Made-up lab", 0), calendar.firstMorning(LocalDate(2026, 12, 9), zone))
    assertEquals(listOf(BriefingClass("Made-up lab", LocalTime(9, 0))), calendar.classesOn(LocalDate(2026, 12, 9), zone))
    // Tuesday is taken from leaving for the class to being back from it.
    assertEquals(listOf(BusyTime(LocalDateTime(2026, 12, 8, 7, 50), LocalDateTime(2026, 12, 8, 9, 25))), calendar.busyOn(LocalDate(2026, 12, 8), zone))
    // Thursday: only something that doesn't plan the night. It's on the regular schedule, so the briefing says it.
    assertNull(calendar.firstMorning(LocalDate(2026, 12, 10), zone))
    assertEquals(listOf(BriefingClass("Made-up errand", LocalTime(7, 0), EventType.Appointment)), calendar.classesOn(LocalDate(2026, 12, 10), zone))
  }

  @Test
  fun bedtime_works_back_from_the_regular_class() = withDb { db ->
    fill(db)
    val store = EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { zone }, StoredEveningCalendar(db))
    // 8:00 class, 10 minutes away, 45 to get ready and 8 hours of sleep: bed by 11:05 PM.
    assertEquals("Bed by 11:05 PM for Made-up CS 101.", store.describeTonight())
    assertEquals(listOf(BriefingClass("Made-up CS 101", LocalTime(8, 0))), store.classesOn(LocalDate(2026, 12, 8)))
  }

  private suspend fun fill(db: WaypointDatabase) {
    val school = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "calendar.example.com", position = 0, addedAt = "2026-11-01T09:00:00"))
    db.regularSchedule().insert(
      RegularEntryEntity(name = "Made-up CS 101", type = "Class", days = "Tuesday", startTime = "08:00", endTime = "09:15", travelMinutes = 10, addedAt = "2026-11-01T09:00:00")
    )
    db.regularSchedule().insert(
      RegularEntryEntity(name = "Made-up errand", type = "Appointment", days = "Thursday", startTime = "07:00", endTime = "07:30", planNight = false, addedAt = "2026-11-01T09:00:00")
    )
    db.calendars().insertOccurrences(
      listOf(
        // Wednesday 9:00 to 10:50 in Chicago.
        OccurrenceEntity(
          calendarId = school, eventUid = "lab", occurrence = "", title = "Made-up lab", group = null, allDay = false,
          startAt = "2026-12-09T15:00:00Z", endAt = "2026-12-09T16:50:00Z", date = "2026-12-09", endDate = null,
          type = "Class", guess = "Class", confidence = 90, typeSource = "guess",
        )
      )
    )
  }

  private fun withDb(block: suspend (WaypointDatabase) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db) }
    } finally {
      db.close()
    }
  }
}
