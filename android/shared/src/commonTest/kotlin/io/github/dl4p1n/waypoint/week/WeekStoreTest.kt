package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.TodoFilterEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.filters.FilterSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * The Week page read from the database opened as the iPhone opens it (bundled SQLite), on the iPhone simulator and the
 * JVM: the regular schedule, the calendar rows sync brought from the PC, To do's items and filters, and Done on a
 * calendar event. Made-up data; Dec 6 2026 is a Sunday, and the phone is in Chicago, where the stored instants are UTC.
 */
class WeekStoreTest {
  private val zone = TimeZone.of("America/Chicago")
  private val sunday = LocalDate(2026, 12, 6)
  private val now = LocalDateTime(2026, 12, 7, 12, 0, 0)

  private suspend fun fill(db: WaypointDatabase): Long {
    val school = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "calendar.example.com", position = 0, addedAt = "2026-11-01T09:00:00"))
    db.regularSchedule().insert(
      RegularEntryEntity(name = "Made-up shift", type = "Shift", days = "Tuesday,Thursday", startTime = "06:00", endTime = "09:00", addedAt = "2026-11-01T09:00:00")
    )
    // A row from a newer PC that this phone can't read is left out, not the whole schedule.
    db.regularSchedule().insert(RegularEntryEntity(name = "Odd", type = "Nap", days = "Monday", startTime = "13:00", endTime = "14:00", addedAt = "2026-11-01T09:00:00"))
    val paper = db.items().insert(ItemEntity(kind = "Deadline", title = "Paper 2", dueDate = "2026-12-08"))
    db.items().insert(ItemEntity(kind = "Reminder", title = "Call the made-up office", dueDate = "2026-12-09", dueTime = "15:00"))
    db.items().insert(ItemEntity(kind = "Task", title = "Someday"))
    db.calendars().insertOccurrences(
      listOf(
        // Tuesday 10:00 to 10:50 in Chicago.
        occurrence(school, "lecture", "Lecture", "2026-12-08", "2026-12-08T16:00:00Z", "2026-12-08T16:50:00Z", "Class", group = "CS 220 - Fall 2026"),
        occurrence(school, "paper", "Paper 2", "2026-12-08", "2026-12-09T05:59:00Z", "2026-12-09T05:59:00Z", "Deadline", matched = paper),
        occurrence(school, "trip", "Made-up trip", "2026-12-10", null, null, "Event", endDate = "2026-12-12"),
        // Last week's, read only as the day before the week starts.
        occurrence(school, "old", "Made-up old", "2026-12-04", "2026-12-04T16:00:00Z", "2026-12-04T17:00:00Z", "Appointment"),
      )
    )
    db.todoFilters().insert(TodoFilterEntity(name = "Personal", source = FilterSource.Personal.name))
    return school
  }

  private fun occurrence(
    calendar: Long,
    uid: String,
    title: String,
    date: String,
    start: String?,
    end: String?,
    type: String,
    group: String? = null,
    endDate: String? = null,
    matched: Long? = null,
  ) =
    OccurrenceEntity(
      calendarId = calendar, eventUid = uid, occurrence = "", title = title, group = group, allDay = start == null, startAt = start, endAt = end,
      date = date, endDate = endDate, type = type, guess = type, confidence = 90, typeSource = "guess",
      matchedItemId = matched, matchSource = matched?.let { OccurrenceEntity.MATCH_AUTO },
    )

  @Test
  fun theWeekReadsTheScheduleCalendarsAndItems() = withStore { db, store ->
    val school = fill(db)
    val view = store.observeWeek(sunday).first()
    assertEquals("Dec 6 to 12", view.label)
    assertTrue(view.isThisWeek)
    assertEquals(1, view.undated)

    val tuesday = view.plan.days[2]
    assertEquals(listOf("Made-up shift", "Lecture"), tuesday.blocks.map { it.entry.title })
    assertEquals(listOf(WeekBlockKind.Work, WeekBlockKind.Regular), tuesday.blocks.map { it.entry.kind })
    // The deadline matched to Paper 2 shows once, as the typed item.
    assertEquals(listOf("Paper 2"), tuesday.strip.map { it.title })
    assertNotNull(tuesday.strip.single().item)
    assertEquals(listOf("Call the made-up office"), view.plan.days[3].blocks.map { it.entry.title })
    assertEquals(listOf("Made-up trip", "Made-up trip"), (4..5).flatMap { view.plan.days[it].strip.map { s -> s.title } })
    assertTrue(view.plan.days.none { day -> day.blocks.any { it.entry.title == "Made-up old" || it.entry.title == "Odd" } })

    // The filters: the school with its group, then Personal.
    assertEquals(listOf("Made-up school", "CS 220", "Personal"), view.filters.map { it.name })
    val atSchool = store.observeWeek(sunday, -school).first()
    assertEquals("Made-up school", atSchool.filter?.name)
    assertEquals(listOf("Lecture"), atSchool.plan.days[2].blocks.map { it.entry.title })
    assertEquals(listOf("Paper 2"), atSchool.plan.days[2].strip.map { it.title })
  }

  @Test
  fun anEventOfSeveralDaysIsReadThroughItsLastDayOnly() = withStore { db, _ ->
    fill(db)
    // The trip is Dec 10 and 11: its end date is the day after.
    suspend fun on(day: String) = db.calendars().occurrencesBetween(day, day).map { it.title }
    assertEquals(listOf(emptyList(), listOf("Made-up trip"), listOf("Made-up trip"), emptyList()), listOf(on("2026-12-09"), on("2026-12-10"), on("2026-12-11"), on("2026-12-12")))
    assertEquals(listOf("Made-up trip"), db.calendars().observeBetween("2026-12-11", "2026-12-20").first().map { it.title })
    assertEquals(emptyList(), db.calendars().observeBetween("2026-12-12", "2026-12-20").first().map { it.title })
  }

  @Test
  fun doneOnACalendarEventThatShowsAsATypedItemMarksBoth() = withStore { db, store ->
    fill(db)
    val paper = db.calendars().occurrencesBetween("2026-12-08", "2026-12-08").first { it.title == "Paper 2" }
    store.setDone(paper.id, true)
    assertTrue(db.calendars().occurrence(paper.id)!!.done)
    assertEquals("2026-12-07T12:00:00", db.calendars().occurrence(paper.id)!!.doneAt)
    assertTrue(db.items().find(paper.matchedItemId!!)!!.done)

    store.setDone(paper.id, false)
    assertFalse(db.calendars().occurrence(paper.id)!!.done)
    assertFalse(db.items().find(paper.matchedItemId!!)!!.done)
  }

  @Test
  fun theModelMovesByWeekPicksAFilterAndTicksBoxes() = withStore { db, store ->
    fill(db)
    val scope = CoroutineScope(Dispatchers.Default)
    try {
      val model = WeekModel(store, scope, times = flowOf(now))
      val first = withTimeout(5_000) { model.state.first { it.loaded } }
      assertEquals(sunday, first.start)

      model.next()
      assertEquals("Dec 13 to 19", withTimeout(5_000) { model.state.first { it.view?.label == "Dec 13 to 19" } }.view?.label)
      model.thisWeek()
      val back = withTimeout(5_000) { model.state.first { it.view?.label == "Dec 6 to 12" } }.view!!

      model.pickFilter(back.filters.first { it.source == FilterSource.Personal })
      val personal = withTimeout(5_000) { model.state.first { it.view?.filter?.source == FilterSource.Personal } }.view!!
      assertEquals(listOf("Made-up shift"), personal.plan.days[2].blocks.map { it.entry.title })

      val reminder = personal.plan.days[3].blocks.single().entry
      model.toggleDone(reminder)!!.join()
      val done = withTimeout(5_000) { model.state.first { it.view?.plan?.days?.get(3)?.blocks?.singleOrNull()?.entry?.done == true } }
      assertTrue(done.view!!.plan.days[3].blocks.single().entry.done)
    } finally {
      // Wait for work under way to stop before the database closes (see BudgetModelTest).
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  private fun withStore(block: suspend (WaypointDatabase, WeekStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, WeekStore(db, SharedFiles.rules, { now }, { zone })) }
    } finally {
      db.close()
    }
  }
}
