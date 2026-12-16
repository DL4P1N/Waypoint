package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.calendar.LeaveDemo
import io.github.dl4p1n.waypoint.calendar.LeaveSettings
import io.github.dl4p1n.waypoint.calendar.LeaveSource
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * Time to leave set ahead on the iPhone, from the shared database: a regular class and a calendar appointment with
 * minutes to get there, and a work shift that gets none. Made-up schedule; the phone is on UTC so times read plainly.
 * Dec 7 2026 is a Monday.
 */
class LeavePhoneRemindersTest {
  private var now = LocalDateTime(2026, 12, 7, 12, 0)

  private suspend fun fill(db: WaypointDatabase) {
    val added = "2026-11-01T09:00:00"
    db.regularSchedule().insert(RegularEntryEntity(name = "CS 101", type = "Class", place = "Room 100", days = "Monday,Wednesday", startTime = "14:00", endTime = "15:00", travelMinutes = 20, addedAt = added))
    db.regularSchedule().insert(RegularEntryEntity(name = "Made-up café", type = "Shift", days = "Tuesday", startTime = "09:00", endTime = "13:00", travelMinutes = 20, leaveAlerts = true, addedAt = added))
    val calendar = db.calendars().insert(CalendarEntity(name = "Made-up", host = "calendar.example.com", travelMinutes = 30, leaveAlerts = true, addedAt = added))
    db.calendars().insertOccurrences(
      listOf(
        OccurrenceEntity(
          calendarId = calendar, eventUid = "dentist", occurrence = "2026-12-08", title = "Made-up dentist", allDay = false, startAt = "2026-12-08T16:00:00Z",
          endAt = "2026-12-08T17:00:00Z", date = "2026-12-08", type = "Appointment", guess = "Appointment", confidence = 100, typeSource = "user",
        )
      )
    )
  }

  @Test
  fun classes_and_appointments_get_both_alerts_and_a_shift_none() = withDb { db ->
    fill(db)
    val planned = LeavePhoneReminders(db) { TimeZone.UTC }.planned(now)
    assertEquals(
      listOf(
        LocalDateTime(2026, 12, 7, 13, 25) to "CS 101 coming up",
        LocalDateTime(2026, 12, 7, 13, 40) to "Time to leave",
        LocalDateTime(2026, 12, 8, 15, 15) to "Made-up dentist coming up",
        LocalDateTime(2026, 12, 8, 15, 30) to "Time to leave",
        LocalDateTime(2026, 12, 9, 13, 25) to "CS 101 coming up",
        LocalDateTime(2026, 12, 9, 13, 40) to "Time to leave",
        LocalDateTime(2026, 12, 14, 13, 25) to "CS 101 coming up",
        LocalDateTime(2026, 12, 14, 13, 40) to "Time to leave",
      ),
      planned.map { it.at to it.title },
    )
    assertEquals("Leave by 3:30 PM.", planned[2].body)
    assertTrue(planned.none { "café" in it.title || "café" in it.body })
  }

  @Test
  fun the_refill_sets_them_with_the_rest_and_follows_a_change() = withDb { db ->
    fill(db)
    val prefs = MemoryKeyValues()
    val evening = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
    evening.setWeekOn(false)
    val center = NotificationRefillTest.FakeCenter { now }
    center.access = NotificationAccess.Allowed
    val refill =
      NotificationRefill(
        center,
        PhoneReminders(db, { now }),
        evening,
        prefs,
        calendar = CalendarPhoneReminders(db, SharedFiles.rules, leaveAlerts = true) { TimeZone.UTC },
        leave = LeavePhoneReminders(db) { TimeZone.UTC },
      )
    val report = refill.refill()
    assertEquals(8, report.leave)
    assertTrue("leave=8" in report.describe())
    assertEquals(8, center.pending.keys.count { it.startsWith("leave:") })
    // The appointment's Time to leave stands in for its 30 minutes before, as on Android; the evening before stays.
    val dentist = center.pending.values.filter { it.kind == PhoneKind.Calendar && it.title == "Made-up dentist" }
    assertEquals(listOf("Tomorrow: Made-up dentist at 4:00 PM"), dentist.map { it.body })

    // Minutes to get there set to 0 for the class in Settings: its alerts go on the next refill.
    val settings = LeaveSettings(db)
    val places = settings.observe().first()
    assertEquals(listOf(LeaveSource.Calendar to "Made-up", LeaveSource.Regular to "CS 101"), places.map { it.source to it.name })
    val cs = places.single { it.name == "CS 101" }
    assertEquals(CalendarCorrections.TRAVEL_PROBLEM, settings.save(cs, "500", true).text)
    assertEquals(CalendarCorrections.saved("CS 101"), settings.save(cs, "", true).text)
    assertEquals(0, db.regularSchedule().find(cs.id)!!.travelMinutes)
    assertEquals(2, refill.refill().leave)
    assertEquals(2, center.pending.keys.count { it.startsWith("leave:") })

    // Time to leave off for the calendar: none left.
    settings.save(places.single { it.source == LeaveSource.Calendar }, "30", false)
    assertEquals(0, refill.refill().leave)
    assertFalse(center.pending.keys.any { it.startsWith("leave:") })
  }

  @Test
  fun time_to_leave_takes_its_heads_up_out_of_the_list() = withDb { db ->
    fill(db)
    val prefs = MemoryKeyValues()
    val evening = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
    evening.setWeekOn(false)
    val center = NotificationRefillTest.FakeCenter { now }
    center.access = NotificationAccess.Allowed
    val refill = NotificationRefill(center, PhoneReminders(db, { now }), evening, prefs, leave = LeavePhoneReminders(db) { TimeZone.UTC })
    refill.refill()
    val headsUp = center.pending.values.first { it.title == "CS 101 coming up" }
    val leave = center.pending.values.first { it.title == "Time to leave" }
    assertEquals(headsUp.thread, leave.thread)
    assertTrue(headsUp.thread.startsWith("leave:"))

    // The heads-up went out at 1:25 and stays in the list until Time to leave.
    now = LocalDateTime(2026, 12, 7, 13, 30)
    refill.refill()
    assertTrue(headsUp.id in center.delivered)

    // Time to leave went out at 1:40: the next refill takes the heads-up away and leaves Time to leave.
    now = LocalDateTime(2026, 12, 7, 13, 41)
    refill.refill()
    assertFalse(headsUp.id in center.delivered)
    assertTrue(leave.id in center.delivered)

    // Wednesday's, with the app open as Time to leave comes: it goes at once.
    val wednesday = center.pending.values.filter { it.at.date == LocalDate(2026, 12, 9) }
    now = LocalDateTime(2026, 12, 9, 13, 40)
    center.tick()
    assertTrue(wednesday.all { it.id in center.delivered })
    refill.shown(wednesday.single { it.title == "Time to leave" }.id)
    assertEquals(listOf(wednesday.single { it.title == "Time to leave" }.id), center.delivered.filter { it.startsWith("leave:1@") && "2026-12-09" in it })
  }

  @Test
  fun the_demo_class_starts_on_a_quarter_hour_an_hour_or_more_ahead() {
    assertEquals(LocalDateTime(2026, 12, 7, 13, 15), LeaveDemo.start(LocalDateTime(2026, 12, 7, 12, 1)))
    assertEquals(LocalDateTime(2026, 12, 7, 13, 0), LeaveDemo.start(LocalDateTime(2026, 12, 7, 12, 0)))
    assertEquals(LocalDateTime(LocalDate(2026, 12, 8), LocalTime(0, 15)), LeaveDemo.start(LocalDateTime(2026, 12, 7, 23, 10)))
  }

  @Test
  fun the_demo_class_gets_both_alerts() = withDb { db ->
    LeaveDemo.putIn(db, now)
    val planned = LeavePhoneReminders(db) { TimeZone.UTC }.planned(now)
    assertEquals(listOf(LocalDateTime(2026, 12, 7, 12, 25), LocalDateTime(2026, 12, 7, 12, 40)), planned.map { it.at })
    assertEquals("Leave by 12:40 PM. ${LeaveDemo.PLACE}", planned.first().body)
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
