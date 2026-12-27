package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** The regular schedule's shared rules and store, which both phones' Settings use. Made-up classes. */
class RegularScheduleTest {
  private val good =
    ScheduleFields(name = " CS 101 ", days = setOf(DayOfWeek.WEDNESDAY, DayOfWeek.MONDAY), start = LocalTime(9, 0), end = LocalTime(10, 15), place = "ABC 100 ", travel = "20")

  private fun withDb(block: suspend (WaypointDatabase) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db) }
    } finally {
      db.close()
    }
  }

  @Test
  fun the_form_says_what_is_wrong_in_the_pcs_words() {
    assertNull(ScheduleRules.problem(good, others = 0))
    assertEquals("Give it a name, like CS 101 or Soccer practice.", ScheduleRules.problem(good.copy(name = "  "), 0))
    assertEquals("Keep the name under 80 characters.", ScheduleRules.problem(good.copy(name = "x".repeat(81)), 0))
    assertEquals("Pick the days CS 101 happens.", ScheduleRules.problem(good.copy(days = emptySet()), 0))
    assertEquals("Pick when CS 101 starts and ends.", ScheduleRules.problem(good.copy(end = null), 0))
    assertEquals("CS 101 has to end after it starts.", ScheduleRules.problem(good.copy(end = LocalTime(9, 0)), 0))
    assertEquals("Minutes to get there has to be between 0 and 240.", ScheduleRules.problem(good.copy(travel = "241"), 0))
    assertEquals("The last day has to come after the first day.", ScheduleRules.problem(good.copy(startsOn = LocalDate(2026, 12, 7), endsOn = LocalDate(2026, 12, 6)), 0))
    assertEquals("Keep it to 30 or fewer.", ScheduleRules.problem(good, others = 30))
    assertNull(ScheduleRules.problem(good.copy(travel = ""), 29))
  }

  @Test
  fun an_entry_is_trimmed_labelled_and_a_shift_gets_no_time_to_leave() {
    val entry = ScheduleRules.toEntry(good.copy(startsOn = LocalDate(2026, 12, 7)), "7")
    assertEquals("CS 101  Mon, Wed  9:00 AM to 10:15 AM  ABC 100", ScheduleRules.label(entry))
    assertEquals("Class  ·  from Mon, Dec 7  ·  leave 20 minutes early", ScheduleRules.detail(entry))
    assertEquals(good.copy(name = "CS 101", place = "ABC 100", startsOn = LocalDate(2026, 12, 7)), ScheduleFields.of(entry))
    val shift = ScheduleRules.toEntry(good.copy(name = "Front desk", type = EventType.Shift, leaveAlerts = true), "8")
    assertFalse(shift.leaveAlerts)
    assertFalse(ScheduleRules.offersLeave(EventType.Shift))
    assertEquals("Work shift", ScheduleRules.typeName(EventType.Shift))
  }

  /** The notes are read by people who travel to work too, so they say what happens and don't guess why. */
  @Test
  fun the_notes_about_work_shifts_dont_assume_the_person_works_from_home() {
    for (note in listOf(ScheduleRules.WORK_NOTE, ScheduleRules.LIST_NOTE, CalendarCorrections.OPTIONS_NOTE)) {
      assertFalse(note.contains("from home", ignoreCase = true), note)
      assertTrue(note.contains("Work shifts get no"), note)
    }
  }

  @Test
  fun saving_adds_or_changes_a_row_and_a_delete_can_be_undone() = withDb { db ->
    val store = ScheduleStore(db) { LocalDateTime(2026, 12, 7, 9, 0, 0) }
    assertEquals("Saved. Waypoint uses it straight away.", store.save(good).text)
    assertEquals("Saved. Waypoint uses these 2 straight away.", store.save(good.copy(name = "Soccer practice", type = EventType.Event, days = setOf(DayOfWeek.TUESDAY))).text)
    val rows = db.regularSchedule().active()
    assertEquals(listOf("Monday,Wednesday" to 0, "Tuesday" to 1), rows.map { it.days to it.position })
    assertEquals("2026-12-07T09:00:00", rows[0].addedAt)

    // A form that can't be saved writes nothing and says why.
    val refused = store.save(good.copy(name = ""))
    assertFalse(refused.ok)
    assertEquals(2, db.regularSchedule().active().size)

    // Changing one keeps its row, its place in the list and when it was added.
    val (id, _) = store.observeEntries().first().first()
    assertTrue(store.save(good.copy(place = "Room 200", travel = ""), id).ok)
    val changed = store.entry(id)!!
    assertEquals("Room 200" to 0, changed.place to changed.travelMinutes)
    assertEquals(rows[0].addedAt to 0, db.regularSchedule().find(id)!!.let { it.addedAt to it.position })

    val gone = store.delete(id)
    assertEquals("Deleted CS 101", gone.text)
    assertEquals(listOf("Soccer practice"), store.observeEntries().first().map { it.second.name })
    assertNull(store.entry(id))
    gone.undo!!()
    assertEquals(listOf("CS 101", "Soccer practice"), store.observeEntries().first().map { it.second.name })
  }
}
