package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.TodoFilterEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.filters.FilterSource
import kotlin.time.ExperimentalTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/**
 * A made-up week around [today] for a test launch's screenshots (the iPhone's -waypointWeekDemo launch argument): a
 * made-up college calendar with two classes in course groups, an exam, an appointment, a deadline and an all-day
 * fair, as sync would bring them from the PC, a regular café shift and a morning run on the regular schedule, and
 * the Personal filter, so Week shows blocks, markers, the day strip, free time and To do's filters. Nothing here is
 * anyone's real data.
 */
object WeekDemo {
  const val CALENDAR = "Made-up college"

  @OptIn(ExperimentalTime::class)
  suspend fun putIn(db: WaypointDatabase, today: LocalDate, zone: TimeZone) {
    val sunday = WeekLayout.startOf(today)
    val added = StoredForms.storeMoment(LocalDateTime(sunday, LocalTime(9, 0)))!!
    val college = db.calendars().insert(CalendarEntity(name = CALENDAR, host = "calendar.example.com", position = 0, addedAt = added))
    db.regularSchedule().insert(
      RegularEntryEntity(name = "Made-up café shift", type = "Shift", place = "Corner café", days = "Tuesday,Thursday,Saturday", startTime = "17:00", endTime = "21:00", addedAt = added)
    )
    db.regularSchedule().insert(RegularEntryEntity(name = "Morning run", type = "Event", days = "Monday,Wednesday", startTime = "07:00", endTime = "07:45", addedAt = added))

    fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime(sunday.plus(day, DateTimeUnit.DAY), LocalTime(hour, minute)).toInstant(zone).toString()
    fun event(uid: String, title: String, day: Int, from: Pair<Int, Int>?, to: Pair<Int, Int>?, type: String, group: String? = null, place: String? = null): OccurrenceEntity {
      val date = sunday.plus(day, DateTimeUnit.DAY).toString()
      return OccurrenceEntity(
        calendarId = college, eventUid = uid, occurrence = date, title = title, group = group, allDay = from == null,
        startAt = from?.let { at(day, it.first, it.second) }, endAt = to?.let { at(day, it.first, it.second) }, date = date, location = place,
        repeats = type == "Class", type = type, guess = type, confidence = 90, typeSource = "guess",
      )
    }
    val chemistry = "CHEM 110 - Made-up term"
    val math = "MATH 140 - Made-up term"
    db.calendars().insertOccurrences(
      listOf(1, 3, 5).map { event("chem-lecture", "CHEM 110 Lecture", it, 10 to 0, 10 to 50, "Class", chemistry, "Science Hall 101") } +
        listOf(2, 4).map { event("math-class", "MATH 140", it, 9 to 30, 10 to 45, "Class", math, "Room 204") } +
        listOf(
          event("chem-exam", "CHEM 110 Exam 2", 5, 13 to 0, 14 to 0, "Exam", chemistry, "Science Hall 101"),
          event("essay", "Essay draft due", 4, 23 to 59, 23 to 59, "Deadline", math),
          event("dentist", "Made-up dentist", 2, 15 to 0, 16 to 0, "Appointment", place = "12 Example St"),
          event("fair", "Club fair", 3, null, null, "Event"),
        )
    )
    db.todoFilters().insert(TodoFilterEntity(name = "Personal", source = FilterSource.Personal.name))
  }
}
