package io.github.dl4p1n.waypoint.debug

import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.week.WeekLayout
import io.github.dl4p1n.waypoint.data.calendar.MemoryLinkStore
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Debug builds only: a made-up regular schedule and two made-up calendars for the demo, so Week, Settings, the top
 * bar and To do's calendar filters have something to show. The second is a made-up school calendar in Canvas's style,
 * whose "[MADE 101]" suffixes make course groups nested under it. The calendar is read from text here, never from the internet: its link is a made-up
 * example.com address kept only in a store in memory, so the app never fetches it.
 */
object ScheduleDemo {
  suspend fun fill(app: WaypointApp) {
    val s = app.schedule
    s.saveEntry(ScheduleDraft("CS 101", EventType.Class, setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime.of(9, 0), LocalTime.of(10, 15), "ABC 100", "20"))
    s.saveEntry(ScheduleDraft("Soccer practice", EventType.Event, setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), LocalTime.of(17, 30), LocalTime.of(19, 0), "Riverside field", "15"))
    s.saveEntry(ScheduleDraft("Front desk", EventType.Shift, setOf(DayOfWeek.SATURDAY), LocalTime.of(10, 0), LocalTime.of(16, 0), leaveAlerts = false))

    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val sunday = WeekLayout.startOf(today.toKotlinLocalDate()).toJavaLocalDate()
    val text = calendar(today, sunday, zone)
    val school = school(today, zone)
    val offline =
      ScheduleRepository(
        app.database,
        MemoryLinkStore(),
        CalendarFetcher({ url, _, _ -> HttpAnswer(200, emptyMap(), (if (SCHOOL in url) school else text).toByteArray()) }),
        rules = { SharedCalendarFiles.rules(app.assets) },
        zones = { SharedCalendarFiles.windowsZones(app.assets) },
      )
    // A typed deadline that's also on the calendar, so To do shows one row with Not the same.
    app.repository.add(Item(0, ItemKind.Deadline, "Lab report", today.plusDays(2), LocalTime.of(23, 59)))
    offline.addLink("https://calendar.example.com/made-up-family.ics")
    // A corrected series and a hidden one, so Week and Settings show what corrections do.
    val calendarId = app.database.calendars().active().last().id
    s.correctSeries(calendarId, "demo-office-hours", EventType.Class)
    s.correctSeries(calendarId, "demo-trash", null)
    offline.addLink("https://calendar.example.com/$SCHOOL.ics")
    s.matchTypedItems()
  }

  private const val SCHOOL = "made-up-school"

  /** A made-up school calendar as Canvas writes one: assignments due at 11:59 PM with the course in brackets. */
  private fun school(today: LocalDate, zone: ZoneId): String {
    fun due(uid: String, title: String, days: Long) =
      listOf("BEGIN:VEVENT", "UID:$uid", "DTSTART:${at(today.plusDays(days), 23, 59, zone)}", "DTEND:${at(today.plusDays(days), 23, 59, zone)}", "SUMMARY:$title", "END:VEVENT")
    val lines =
      listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Made up//Demo school//EN", "X-WR-CALNAME:Made-up school") +
        due("demo-made-paper", "Paper 2 due [MADE 101]", 1) +
        due("demo-made-reading", "Reading response 5 homework [MADE 101 - Fall 2026]", 3) +
        due("demo-made-problems", "Problem set 4 assignment [MADE 220]", 2) +
        due("demo-made-lab", "Quiz 3 [MADE 220]", 6) +
        listOf("END:VCALENDAR")
    return lines.joinToString("\r\n", postfix = "\r\n")
  }

  private val utc = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
  private val day = DateTimeFormatter.BASIC_ISO_DATE

  private fun at(date: LocalDate, hour: Int, minute: Int, zone: ZoneId) = utc.format(date.atTime(hour, minute).atZone(zone).withZoneSameInstant(ZoneOffset.UTC))

  private fun calendar(today: LocalDate, sunday: LocalDate, zone: ZoneId): String {
    val lab = sunday.minusWeeks(3).plusDays(2)
    val lines =
      listOf(
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//Made up//Demo//EN",
        "X-WR-CALNAME:Family (made up)",
        "BEGIN:VEVENT",
        "UID:demo-dentist",
        "DTSTART:${at(today.plusDays(1), 15, 0, zone)}",
        "DTEND:${at(today.plusDays(1), 16, 0, zone)}",
        "SUMMARY:Dentist",
        "LOCATION:412 Oak Ave",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-trip",
        "DTSTART;VALUE=DATE:${day.format(sunday.plusDays(5))}",
        "DTEND;VALUE=DATE:${day.format(sunday.plusDays(7))}",
        "SUMMARY:Made-up family trip",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-lab",
        "DTSTART:${at(lab, 14, 0, zone)}",
        "DTEND:${at(lab, 16, 50, zone)}",
        "RRULE:FREQ=WEEKLY;BYDAY=${lab.dayOfWeek.name.take(2)}",
        "SUMMARY:CHEM 110 Lab",
        "LOCATION:Science 204",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-office-hours",
        "DTSTART:${at(sunday.minusWeeks(2).plusDays(4), 13, 0, zone)}",
        "DTEND:${at(sunday.minusWeeks(2).plusDays(4), 14, 0, zone)}",
        "RRULE:FREQ=WEEKLY;BYDAY=${sunday.plusDays(4).dayOfWeek.name.take(2)}",
        "SUMMARY:Office hours [CHEM 110]",
        "LOCATION:Science 310",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-trash",
        "DTSTART:${at(sunday.minusWeeks(2).plusDays(2), 7, 0, zone)}",
        "DTEND:${at(sunday.minusWeeks(2).plusDays(2), 7, 15, zone)}",
        "RRULE:FREQ=WEEKLY;BYDAY=${sunday.plusDays(2).dayOfWeek.name.take(2)}",
        "SUMMARY:Trash pickup",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-quiz-1",
        "DTSTART:${at(today.plusDays(3), 9, 0, zone)}",
        "DTEND:${at(today.plusDays(3), 9, 30, zone)}",
        "SUMMARY:Quiz 1 [CHEM 110]",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-quiz-2",
        "DTSTART:${at(today.plusDays(10), 9, 0, zone)}",
        "DTEND:${at(today.plusDays(10), 9, 30, zone)}",
        "SUMMARY:Quiz 2 [CHEM 110]",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-pickup",
        "DTSTART:${at(today.plusDays(1), 12, 0, zone)}",
        "DTEND:${at(today.plusDays(1), 12, 30, zone)}",
        "SUMMARY:Pick up Sam",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-volunteer",
        "DTSTART:${at(today.plusDays(4), 9, 0, zone)}",
        "DTEND:${at(today.plusDays(4), 13, 0, zone)}",
        "SUMMARY:Volunteer shift",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-orientation",
        "DTSTART:${at(today.plusDays(5), 9, 0, zone)}",
        "DTEND:${at(today.plusDays(5), 13, 0, zone)}",
        "SUMMARY:Orientation",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-safety",
        "DTSTART:${at(today.plusDays(6), 15, 0, zone)}",
        "DTEND:${at(today.plusDays(6), 16, 0, zone)}",
        "SUMMARY:Lab safety training",
        "END:VEVENT",
        "BEGIN:VEVENT",
        "UID:demo-report",
        "DTSTART:${at(today.plusDays(2), 23, 59, zone)}",
        "SUMMARY:Lab report due [CHEM 110]",
        "END:VEVENT",
        "END:VCALENDAR",
      )
    return lines.joinToString("\r\n", postfix = "\r\n")
  }
}
