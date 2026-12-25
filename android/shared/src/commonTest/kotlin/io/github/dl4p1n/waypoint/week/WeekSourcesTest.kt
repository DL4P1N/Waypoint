package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.TodoFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/** The Week page's sources gathered and filtered, as the Android app's WeekSources does. Made-up data; Dec 6 2026 is a Sunday. */
class WeekSourcesTest {
  private val zone = TimeZone.of("America/Chicago")
  private val sunday = LocalDate(2026, 12, 6)
  private val tuesday = sunday.plus(2, DateTimeUnit.DAY)
  private val now = LocalDateTime(sunday.plus(1, DateTimeUnit.DAY), LocalTime(12, 0))
  private val calendar = CalendarInfo(8, "c8", "Made-up school", "calendar.example.com")

  private fun stored(id: Long, title: String, type: EventType, start: String, minutes: Int = 60, group: String? = null, matched: Long? = null, hidden: Boolean = false): StoredOccurrence {
    val at = LocalDateTime(tuesday, LocalTime.parse(start)).toInstant(zone)
    return StoredOccurrence(
      id = id, calendarId = 8, eventUid = "u$id", occurrence = "", title = title, group = group, allDay = false, start = at, end = at + minutes.minutes,
      date = tuesday, endDate = null, location = null, repeats = false, type = type, matchedItemId = matched, hidden = hidden,
    )
  }

  private val shift = ScheduleEntry("3", "", EventType.Shift, setOf(DayOfWeek.TUESDAY), LocalTime(6, 0), LocalTime(9, 0))
  private val occurrences =
    listOf(
      stored(10, "Lecture", EventType.Class, "10:00", 50, group = "CS 220 - Fall 2026"),
      stored(11, "Paper 2", EventType.Deadline, "23:59", 0, group = "CS 220 - Fall 2026", matched = 2),
      stored(12, "Made-up hidden club", EventType.Event, "18:00", hidden = true),
      stored(13, "Office hours", EventType.Event, "14:00"),
    )
  private val items =
    listOf(
      ItemEntity(1, "Reminder", "Call the made-up office", dueDate = tuesday.toString(), dueTime = "15:00"),
      ItemEntity(2, "Deadline", "Paper 2", dueDate = tuesday.toString()),
      ItemEntity(3, "Task", "Someday"),
      ItemEntity(4, "Task", "Made-up step", dueDate = tuesday.toString(), parentItemId = 2),
      ItemEntity(5, "Task", "Made-up canceled", dueDate = tuesday.toString(), canceled = true, done = true),
      ItemEntity(6, "Shopping", "Milk", dueDate = tuesday.toString()),
      ItemEntity(7, "Task", "Made-up done", done = true),
    )

  private fun week(filter: TodoFilter? = null, filters: List<TodoFilter> = emptyList()): WeekView {
    val commitments = Commitments(listOf(shift), occurrences.mapNotNull { it.toCommitment(calendar) }, zone, SharedFiles.rules)
    return WeekSources.build(sunday, items, commitments, occurrences, now, zone, filter = filter, filters = filters)
  }

  private fun WeekView.titles(): List<String> = plan.days.flatMap { day -> day.blocks.map { it.entry.title } + day.strip.map { it.title } }.sorted()

  @Test
  fun theWeekGathersTheScheduleCalendarsAndDatedItems() {
    val view = week()
    assertEquals("Dec 6 to 12", view.label)
    assertTrue(view.isThisWeek)
    // Someday has no date; done and canceled ones don't count.
    assertEquals(1, view.undated)
    assertEquals("1 item with no date is in the list.", view.undatedLine)
    // A hidden series is left out, the step, the canceled item and Shopping too, and Paper 2 shows once, as the typed item.
    assertEquals(listOf("Call the made-up office", "Lecture", "Office hours", "Paper 2", "Work"), view.titles())
    val paper = view.plan.days[2].strip.single()
    assertEquals(2L, paper.item?.id)
    assertNull(paper.occurrence)
    // The shift is busy, so Tuesday's free time starts after it and the lecture.
    assertEquals(9 * 60, view.plan.days[2].free.first().from)
    assertEquals(10 * 60 + 50, view.plan.days[2].free[1].from)
  }

  @Test
  fun aFilterShowsItsOwnButFreeTimeStillCountsEverything() {
    val school = TodoFilter(-8, "Made-up school", FilterSource.Calendar, calendarId = 8, groups = setOf("CS 220"))
    val personal = TodoFilter(1, "Personal", FilterSource.Personal)
    val filters = listOf(school, personal)

    val atSchool = week(school, filters)
    // Paper 2 stands in for the school's deadline, so it's under the school.
    assertEquals(listOf("Lecture", "Office hours", "Paper 2"), atSchool.titles())
    assertEquals(9 * 60, atSchool.plan.days[2].free.first().from)

    val mine = week(personal, filters)
    assertEquals(listOf("Call the made-up office", "Work"), mine.titles())
    assertFalse(mine.filter == null)
  }

  @Test
  fun aTypedClassShowsOnceUnderPersonalAndItsOwnCourseOnEveryDayItMeets() {
    // Typed CS 220 on Tuesday and Thursday; the calendar has Tuesday's lecture, with no group of its own.
    val typed = ScheduleEntry("4", "CS 220", EventType.Class, setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), LocalTime(9, 0), LocalTime(9, 50))
    val lecture = stored(20, "CS 220 Lecture", EventType.Class, "09:05", 50)
    val grouped = stored(21, "Made-up paper", EventType.Deadline, "23:59", 0, group = "CS 220 - Fall 2026")
    val other = stored(22, "Made-up lab", EventType.Class, "13:00", 50, group = "MATH 221")
    val all = listOf(lecture, grouped, other)
    val school = TodoFilter(-8, "Made-up school", FilterSource.Calendar, calendarId = 8, groups = setOf("CS 220", "MATH 221"))
    val elsewhere = TodoFilter(-9, "Made-up other school", FilterSource.Calendar, calendarId = 9, groups = setOf("CS 220"))
    val course = TodoFilter(-80, "CS 220", FilterSource.Group, calendarId = 8, group = "CS 220")
    val math = TodoFilter(-81, "MATH 221", FilterSource.Group, calendarId = 8, group = "MATH 221")
    val personal = TodoFilter(1, "Personal", FilterSource.Personal)
    val own = TodoFilter(2, "Made-up list", FilterSource.Custom)
    val filters = listOf(school, course, math, elsewhere, personal, own)
    val commitments = Commitments(listOf(typed), all.mapNotNull { it.toCommitment(calendar) }, zone, SharedFiles.rules)

    fun classes(filter: TodoFilter?) =
      WeekSources.build(sunday, emptyList(), commitments, all, now, zone, filter = filter, filters = filters).plan.days.flatMap { day ->
        day.blocks.map { it.entry }.filter { it.title.startsWith("CS 220") }.map { "${it.date.dayOfWeek.name.take(3)} ${it.title}" }
      }

    val both = listOf("TUE CS 220 Lecture", "THU CS 220")
    assertEquals(both, classes(null))
    assertEquals(both, classes(personal))
    assertEquals(both, classes(course))
    assertEquals(both, classes(elsewhere))
    assertEquals(both, classes(school))
    assertEquals(emptyList(), classes(math))
    assertEquals(emptyList(), classes(own))
  }

  @Test
  fun aCalendarEventWithNoEndThatStandsInForATypedEntryIsAsLongAsTheEntry() {
    // A typed class and a typed weekly club (a plain event); the calendar has both with only a start.
    val lecture = ScheduleEntry("4", "CS 220", EventType.Class, setOf(DayOfWeek.TUESDAY), LocalTime(9, 0), LocalTime(9, 50))
    val club = ScheduleEntry("5", "Made-up club", EventType.Event, setOf(DayOfWeek.TUESDAY), LocalTime(18, 0), LocalTime(19, 30))
    val all = listOf(stored(20, "CS 220 Lecture", EventType.Class, "09:05", 0), stored(21, "Made-up club", EventType.Event, "18:00", 0), stored(22, "Made-up talk", EventType.Event, "13:00", 0))
    val commitments = Commitments.of(listOf(lecture, club), all, mapOf(8L to calendar), zone, Regex(SharedFiles.rules.courseCode.pattern))
    val blocks = WeekSources.build(sunday, emptyList(), commitments, all, now, zone).plan.days[2].blocks.map { it.entry }.associateBy { it.title }

    assertEquals(setOf("CS 220 Lecture", "Made-up club", "Made-up talk"), blocks.keys)
    assertEquals(LocalTime(9, 55), blocks.getValue("CS 220 Lecture").end)
    assertEquals(LocalTime(19, 30), blocks.getValue("Made-up club").end)
    // One that is nobody's entry is still an hour.
    assertEquals(LocalTime(14, 0), blocks.getValue("Made-up talk").end)
  }

  @Test
  fun aCheckedOffCalendarClassIsStillDrawnButIsNotBusyTime() {
    val typed = ScheduleEntry("4", "CS 220", EventType.Class, setOf(DayOfWeek.TUESDAY), LocalTime(9, 0), LocalTime(9, 50))
    fun day(done: Boolean): WeekDay {
      val all = listOf(stored(20, "CS 220 Lecture", EventType.Class, "09:05", 50).copy(done = done))
      val commitments = Commitments.of(listOf(typed), all, mapOf(8L to calendar), zone, Regex(SharedFiles.rules.courseCode.pattern))
      return WeekSources.build(sunday, emptyList(), commitments, all, now, zone).plan.days[2]
    }

    assertEquals(listOf("CS 220 Lecture" to false), day(done = false).blocks.map { it.entry.title to it.entry.done })
    assertTrue(day(done = false).free.none { it.from <= 9 * 60 + 30 && it.to >= 9 * 60 + 40 })
    // Checked off: drawn once, crossed out, the typed class doesn't come back, and its time is free.
    assertEquals(listOf("CS 220 Lecture" to true), day(done = true).blocks.map { it.entry.title to it.entry.done })
    assertTrue(day(done = true).free.any { it.from <= 9 * 60 + 30 && it.to >= 9 * 60 + 40 })
  }

  @Test
  fun blocksAndStripEntriesReadAloudWithTheirTypeTimeAndPlace() {
    val view = week()
    val tuesdayBlocks = view.plan.days[2].blocks.map { it.entry }.associateBy { it.title }
    assertEquals("Work, Work shift, 6 AM to 9 AM", WeekSources.describe(tuesdayBlocks.getValue("Work")))
    assertEquals("Lecture, Class, 10 AM to 10:50 AM", WeekSources.describe(tuesdayBlocks.getValue("Lecture")))
    assertEquals("Call the made-up office, Reminder, 3 PM", WeekSources.describe(tuesdayBlocks.getValue("Call the made-up office")))
    assertEquals("Paper 2", WeekSources.describe(view.plan.days[2].strip.single()))
    assertEquals("Made-up chore, 9:00 AM, Done", WeekSources.describe(StripEntry(tuesday, "Made-up chore", LocalTime(9, 0), ItemEntity(9, "Task", "Made-up chore", done = true))))
  }
}
