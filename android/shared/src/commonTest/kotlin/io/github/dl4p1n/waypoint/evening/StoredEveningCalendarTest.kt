package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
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
    // The calendar's class sets the morning and is on the briefing's Class line, as on the PC.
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

  @Test
  fun the_briefing_lists_the_calendars_events_and_classes_as_the_pc_does() = withDb { db ->
    fill(db)
    val school = db.calendars().active().single().id
    val dentist = db.items().insert(ItemEntity(kind = "Event", title = "Made-up dentist", dueDate = "2026-12-08", dueTime = "14:00"))
    fun timed(uid: String, title: String, type: String, date: String, startUtc: String, endUtc: String, matched: Long? = null, hidden: Boolean = false, done: Boolean = false) =
      OccurrenceEntity(
        calendarId = school, eventUid = uid, occurrence = "", title = title, group = null, allDay = false,
        startAt = "${date}T$startUtc:00Z", endAt = "${date}T$endUtc:00Z", date = date, endDate = null,
        type = type, guess = type, confidence = 90, typeSource = "guess", hidden = hidden, done = done,
        matchedItemId = matched, matchSource = matched?.let { OccurrenceEntity.MATCH_AUTO },
      )
    fun allDay(uid: String, title: String, type: String, date: String, endDate: String) =
      OccurrenceEntity(
        calendarId = school, eventUid = uid, occurrence = "", title = title, group = null, allDay = true,
        date = date, endDate = endDate, type = type, guess = type, confidence = 90, typeSource = "guess",
      )
    db.calendars().insertOccurrences(
      listOf(
        // Tuesday in Chicago: the dentist the user also typed in (listed once), advising, and two that never show.
        timed("dentist", "Made-up dentist", "Appointment", "2026-12-08", "20:00", "21:00", matched = dentist),
        timed("advising", "Made-up advising", "Appointment", "2026-12-08", "17:00", "17:30"),
        timed("hidden", "Made-up hidden meeting", "Appointment", "2026-12-08", "22:00", "22:30", hidden = true),
        // A class the user checked off, and one that shows as the typed item it matched.
        timed("skipped", "Made-up skipped class", "Class", "2026-12-08", "18:00", "18:50", done = true),
        timed("review", "Made-up dentist", "Class", "2026-12-08", "20:00", "21:00", matched = dentist),
        timed("checkup", "Made-up checkup", "Appointment", "2026-12-08", "15:00", "15:30", done = true),
        // Monday to Wednesday, a paper due Wednesday, and a haircut on Thursday.
        allDay("fair", "Made-up fair", "Event", "2026-12-07", "2026-12-10"),
        allDay("paper", "Made-up paper", "Deadline", "2026-12-09", "2026-12-10"),
        timed("haircut", "Made-up haircut", "Appointment", "2026-12-10", "16:00", "16:30"),
      )
    )
    var at = LocalDateTime(2026, 12, 8, 7, 30)
    val store = EveningStore(db, { at }, EveningLocal(MemoryKeyValues()), { zone }, StoredEveningCalendar(db))
    store.setWeekOn(false)
    fun lines(text: String) = text.lines().filterNot { it.startsWith("Study window") }

    // Tuesday morning's, as it goes out.
    assertEquals(
      listOf("Class: Made-up CS 101 at 8:00 AM", "Scheduled today: Made-up advising at 11:00 AM, Made-up dentist at 2:00 PM, Made-up fair", "Due tomorrow: Made-up paper"),
      lines(store.checkDue().filterIsInstance<EveningNotice.Summary>().single().text),
    )

    // Wednesday's, set ahead on Tuesday (the iPhone): judged for its own day. The lab is the calendar's class.
    at = LocalDateTime(2026, 12, 8, 12, 0)
    assertEquals(
      listOf("Class: Made-up lab at 9:00 AM", "Scheduled today: Made-up fair", "Due today: Made-up paper", "Scheduled tomorrow: Made-up haircut at 10:00 AM"),
      lines(store.notifications(nights = 2).single { it.id == "briefing:2026-12-09" }.body),
    )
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
