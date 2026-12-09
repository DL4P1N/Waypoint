package io.github.dl4p1n.waypoint.debug

import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.core.week.WeekLayout
import io.github.dl4p1n.waypoint.data.calendar.MemoryLinkStore
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Debug builds only: a made-up regular schedule and one made-up calendar for the demo, so Week, Settings and the top
 * bar have something to show. The calendar is read from text here, never from the internet: its link is a made-up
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
    val sunday = WeekLayout.startOf(today)
    val text = calendar(today, sunday, zone)
    val offline =
      ScheduleRepository(
        app.database,
        MemoryLinkStore(),
        CalendarFetcher({ _, _, _ -> HttpAnswer(200, emptyMap(), text.toByteArray()) }),
        rules = { SharedCalendarFiles.rules(app.assets) },
        zones = { SharedCalendarFiles.windowsZones(app.assets) },
      )
    offline.addLink("https://calendar.example.com/made-up-family.ics")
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
        "UID:demo-report",
        "DTSTART:${at(today.plusDays(2), 23, 59, zone)}",
        "SUMMARY:Lab report due [CHEM 110]",
        "END:VEVENT",
        "END:VCALENDAR",
      )
    return lines.joinToString("\r\n", postfix = "\r\n")
  }
}
