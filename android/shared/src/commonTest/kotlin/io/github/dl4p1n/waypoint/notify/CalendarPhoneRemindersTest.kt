package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.calendar.TypeRuleEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * Calendar events' reminders set ahead on the iPhone: by type, and Remind me before from a synced rule, merged into
 * the list with To do's and the evening's. Made-up calendar; the phone is on UTC so the times read plainly. Dec 7 2026
 * is a Monday.
 */
class CalendarPhoneRemindersTest {
  private var now = LocalDateTime(2026, 12, 7, 12, 0)

  private fun occurrence(calendar: Long, uid: String, title: String, date: String, start: String, type: String) =
    OccurrenceEntity(
      calendarId = calendar, eventUid = uid, occurrence = date, title = title, allDay = false, startAt = start, endAt = start,
      date = date, type = type, guess = type, confidence = 100, typeSource = "user",
    )

  private suspend fun fill(db: WaypointDatabase): Long {
    // Time to leave on, with minutes to get there: without leaveAlerts the appointment keeps its 30 minutes before.
    val calendar =
      db.calendars().insert(CalendarEntity(name = "Made-up", host = "calendar.example.com", travelMinutes = 20, leaveAlerts = true, addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(
      listOf(
        occurrence(calendar, "dentist", "Made-up dentist", "2026-12-08", "2026-12-08T14:00:00Z", "Appointment"),
        occurrence(calendar, "club", "Book club", "2026-12-09", "2026-12-09T18:00:00Z", "Event"),
        occurrence(calendar, "club", "Book club", "2026-12-16", "2026-12-16T18:00:00Z", "Event"),
        // A plain event without a rule gets nothing.
        occurrence(calendar, "walk", "Walk", "2026-12-09", "2026-12-09T08:00:00Z", "Event"),
        // Past the two weeks ahead.
        occurrence(calendar, "club", "Book club", "2026-12-30", "2026-12-30T18:00:00Z", "Event"),
      )
    )
    // Remind me before, set on another device and synced.
    db.typeRules().insert(TypeRuleEntity(calendarId = calendar, scope = TypeRuleEntity.SERIES, key = "club", remindBefore = 15, title = "Book club", createdAt = "2026-12-01T09:00:00"))
    return calendar
  }

  @Test
  fun remindersByTypeAndRemindMeBeforeAreSetAhead() = withDb { db ->
    fill(db)
    val planned = CalendarPhoneReminders(db, SharedFiles.rules) { TimeZone.UTC }.planned(now)
    assertEquals(
      listOf(
        Triple(LocalDateTime(2026, 12, 7, 19, 0), "Made-up dentist", "Tomorrow: Made-up dentist at 2:00 PM"),
        Triple(LocalDateTime(2026, 12, 8, 13, 30), "Made-up dentist", "Starts at 2:00 PM"),
        Triple(LocalDateTime(2026, 12, 9, 17, 45), "Book club", "Starts at 6:00 PM"),
        Triple(LocalDateTime(2026, 12, 16, 17, 45), "Book club", "Starts at 6:00 PM"),
      ),
      planned.map { Triple(it.at, it.title, it.body) },
    )
    assertTrue(planned.all { it.kind == PhoneKind.Calendar && it.category == PhoneActions.CALENDAR && it.extras[PhoneActions.PAGE] == "Week" })
    assertTrue(planned.all { it.id.startsWith("remind:calendar:") })
    // The same ids every time.
    assertEquals(planned.map { it.id }, CalendarPhoneReminders(db, SharedFiles.rules) { TimeZone.UTC }.planned(now).map { it.id })

    // Once the evening reminder's time has passed it isn't set again.
    now = LocalDateTime(2026, 12, 7, 20, 0)
    assertEquals(3, CalendarPhoneReminders(db, SharedFiles.rules) { TimeZone.UTC }.planned(now).size)
  }

  @Test
  fun anAppointmentTypedInTheScheduleTooLeavesGettingThereToTimeToLeave() = withDb { db ->
    val calendar = db.calendars().insert(CalendarEntity(name = "Made-up", host = "calendar.example.com", addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(
      listOf(
        occurrence(calendar, "physio", "Made-up physio", "2026-12-08", "2026-12-08T15:00:00Z", "Appointment").copy(endAt = "2026-12-08T15:45:00Z"),
        occurrence(calendar, "dentist", "Made-up dentist", "2026-12-08", "2026-12-08T10:00:00Z", "Appointment"),
      )
    )
    fun starts(list: List<PhoneNotification>) = list.filter { it.body.startsWith("Starts at") }.map { it.title }
    // Only in the calendar: both get their 30 minutes before.
    assertEquals(listOf("Made-up dentist", "Made-up physio"), starts(CalendarPhoneReminders(db, SharedFiles.rules, leaveAlerts = true) { TimeZone.UTC }.planned(now)))

    // Physio is typed too, 20 minutes away with Time to leave, which is its alert for getting there.
    db.regularSchedule().insert(
      RegularEntryEntity(name = "Made-up physio", type = "Appointment", days = "Tuesday", startTime = "15:00", endTime = "15:45", travelMinutes = 20, addedAt = "2026-11-01T09:00:00")
    )
    val planned = CalendarPhoneReminders(db, SharedFiles.rules, leaveAlerts = true) { TimeZone.UTC }.planned(now)
    assertEquals(listOf("Made-up dentist"), starts(planned))
    assertEquals(listOf("Tomorrow: Made-up dentist at 10:00 AM", "Tomorrow: Made-up physio at 3:00 PM"), planned.filter { it.body.startsWith("Tomorrow") }.map { it.body }.sorted())
    val leave = LeavePhoneReminders(db) { TimeZone.UTC }.planned(now).filter { it.at.date == LocalDate(2026, 12, 8) }
    assertEquals(listOf(LocalDateTime(2026, 12, 8, 14, 25), LocalDateTime(2026, 12, 8, 14, 40)), leave.map { it.at })

    // A phone that shows no Time to leave keeps the 30 minutes before, and so does Remind me before.
    assertEquals(listOf("Made-up dentist", "Made-up physio"), starts(CalendarPhoneReminders(db, SharedFiles.rules) { TimeZone.UTC }.planned(now)))
    db.typeRules().insert(TypeRuleEntity(calendarId = calendar, scope = TypeRuleEntity.SERIES, key = "physio", remindBefore = 60, title = "Made-up physio", createdAt = "2026-12-01T09:00:00"))
    val asked = CalendarPhoneReminders(db, SharedFiles.rules, leaveAlerts = true) { TimeZone.UTC }.planned(now).filter { it.title == "Made-up physio" }
    assertEquals(listOf(LocalDateTime(2026, 12, 8, 14, 0)), asked.map { it.at })
  }

  @Test
  fun theEveningBeforeChoiceAndTheRefillsList() = withDb { db ->
    val calendar = fill(db)
    val rule = db.typeRules().find(calendar, TypeRuleEntity.SERIES, "club")!!
    db.typeRules().update(rule.copy(remindBefore = CalendarCorrections.EVENING_BEFORE))
    val prefs = MemoryKeyValues()
    val evening = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
    evening.setWeekOn(false)
    val center = NotificationRefillTest.FakeCenter { now }
    center.access = NotificationAccess.Allowed
    val refill = NotificationRefill(center, PhoneReminders(db, { now }), evening, prefs, calendar = CalendarPhoneReminders(db, SharedFiles.rules) { TimeZone.UTC })
    val report = refill.refill()
    assertEquals(4, report.calendar)
    val club = center.pending.values.filter { it.title == "Book club" }
    assertEquals(listOf(LocalDateTime(2026, 12, 8, 19, 0), LocalDateTime(2026, 12, 15, 19, 0)), club.map { it.at }.sorted())
    assertTrue(club.all { it.body == "Tomorrow at 6:00 PM" })
    assertTrue(center.categories.any { it.id == PhoneActions.CALENDAR && it.actions.single().title == "Got it" })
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
