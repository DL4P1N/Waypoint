package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Which shifts estimated pay counts, by the cases the PC's PayShiftsTests.cs runs too, and from the phone's own calendar tables. */
class PayShiftsTest {
  private val zone = TimeZone.of("America/New_York")

  // A Monday. The 10th pays for Oct 19 to Nov 3, and the 25th for Nov 4 to Nov 18.
  private val today = LocalDate(2026, 11, 2)
  private val paycheck = ScheduleRow(1, "Paycheck", 85000, "10,25", earlierOnWeekend = true)
  private val rate = mapOf("hourly_rate" to "20.00")

  @Test
  fun every_shared_case_counts_as_expected() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/budget/pay-shift-vectors.json")).jsonObject.getValue("cases").jsonArray
    assertTrue(cases.size >= 14, "The shared file should hold at least 14 cases, has ${cases.size}")
    fun rows(node: JsonElement) = node.jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.contentOrNull } }
    val failures = cases.map { it.jsonObject }.mapNotNull { case ->
      val weekly = rows(case.getValue("weekly"))
      val dates = rows(case.getValue("dates"))
      val calendar = rows(case.getValue("calendar")).map { WorkCalendarShift(it[0]!!, LocalDateTime.parse(it[1]!!), LocalDateTime.parse(it[2]!!)) }
      val shiftsOn = PayShifts.join(calendar) { date ->
        val dated = dates.filter { it[0] == date.toString() }
        val hours = dated.ifEmpty { weekly.filter { it[0] == BudgetText.dayName(date.dayOfWeek) } }
        hours.filter { it[1] != null }.map { WorkShift(date, LocalTime.parse(it[1]!!), LocalTime.parse(it[2]!!)) } to dated.isNotEmpty()
      }
      val through = LocalDate.parse(case.getValue("through").jsonPrimitive.content)
      val counted = generateSequence(LocalDate.parse(case.getValue("from").jsonPrimitive.content)) { it.plusDays(1) }.takeWhile { it <= through }
        .flatMap(shiftsOn).map { listOf(it.date.toString(), it.start.toString(), it.end.toString(), it.calendar) }.toList()
      val expected = rows(case.getValue("expected"))
      if (expected == counted) null else "${case["name"]}:\n  expected $expected\n  actual   $counted"
    }
    if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
  }

  @Test
  fun a_night_shift_counts_in_the_period_it_starts_in_with_the_hours_the_clock_shows() {
    // Oct 31 at 10 PM to 6 AM the day the clocks go back, and Nov 3 at 10 PM to 6 AM, both 8 hours as typed ones are.
    val rota = listOf(WorkCalendarRow("Rota", "2026-11-01T02:00:00Z", "2026-11-01T11:00:00Z"), WorkCalendarRow("Rota", "2026-11-04T03:00:00Z", "2026-11-04T11:00:00Z"))
    val pay = BudgetBook(BudgetData(schedule = listOf(paycheck), preferences = rate, workCalendar = rota), zone, null).forecastSchedule(today).single()

    assertEquals(27520L, pay.amountOn(LocalDate(2026, 11, 10)))
    assertEquals(85000L, pay.amountOn(LocalDate(2026, 11, 25)))
  }

  @Test
  fun the_same_shift_in_the_work_hours_counts_once_and_the_estimate_names_the_calendar() {
    val rota = listOf(WorkCalendarRow("Rota", "2026-11-04T14:00:00Z", "2026-11-04T22:00:00Z"), WorkCalendarRow("Rota", "2026-11-05T14:00:00Z", "2026-11-05T18:00:00Z"))
    val data = BudgetData(schedule = listOf(paycheck), preferences = rate, workHours = listOf(WorkHourRow("Wednesday", "09:00", "17:00")), workCalendar = rota)
    val line = BudgetBook(data, zone, null).describePay(LocalDate(2026, 11, 10))

    // Three Wednesdays, one of them in the calendar too, and Thursday's four hours.
    val how = "How this is worked out: from your shifts at \$20.00 an hour. It pays for Nov 4 to Nov 18: 28 hours on your schedule (12 of them from shifts in the calendar Rota) × \$20.00 × 86% take-home"
    assertTrue(line.contains(how), line)
  }

  @Test
  fun only_a_calendar_set_to_usually_work_shift_counts_and_only_its_timed_shifts() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val store = BudgetStore(db, { LocalDateTime(2026, 11, 2, 9, 0) }, zone)
        val life = calendar(db, "Made up life", null)
        val rota = calendar(db, "Rota", EventType.Shift.name)
        db.calendars().insertOccurrences(
          listOf(
            event(life, "other calendar"),
            event(rota, "worked").copy(done = true),
            event(rota, "hidden").copy(hidden = true),
            event(rota, "party").copy(type = EventType.Event.name),
            event(rota, "on call").copy(allDay = true, startAt = null, endAt = null),
          )
        )
        val worked = WorkCalendarRow("Rota", "2026-11-04T14:00:00Z", "2026-11-04T22:00:00Z")
        assertEquals(listOf(worked), store.observe().first().workCalendar)

        // Choosing the other calendar counts its shift too, and a calendar taken off counts for nothing.
        db.calendars().update(db.calendars().find(life)!!.copy(usually = EventType.Shift.name))
        assertEquals(listOf("Made up life", "Rota"), store.snapshot().workCalendar.map { it.calendar })
        db.calendars().remove(life, "2026-11-02T09:00:00")
        assertEquals(listOf(worked), store.snapshot().workCalendar)
      }
    } finally {
      db.close()
    }
  }

  private suspend fun calendar(db: WaypointDatabase, name: String, usually: String?): Long =
    db.calendars().insert(CalendarEntity(name = name, usually = usually, addedAt = "2026-11-01T09:00:00", uid = name))

  private fun event(calendarId: Long, title: String) =
    OccurrenceEntity(
      calendarId = calendarId, eventUid = title, occurrence = "", title = title, allDay = false, startAt = "2026-11-04T14:00:00Z", endAt = "2026-11-04T22:00:00Z",
      date = "2026-11-04", type = EventType.Shift.name, guess = EventType.Shift.name, typeSource = "user",
    )
}
