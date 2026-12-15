package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** The iPhone's made-up demo week (-waypointWeekDemo) fills the Week page: classes, a shift, markers, the strip and filters. */
class WeekDemoTest {
  private val zone = TimeZone.of("America/Chicago")

  @Test
  fun theDemoWeekShowsEveryKindOfBlock() {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        // Wednesday Dec 9 2026; the week starts on Sunday Dec 6.
        val now = LocalDateTime(2026, 12, 9, 8, 0)
        WeekDemo.putIn(db, now.date, zone)
        val view = WeekStore(db, SharedFiles.rules, { now }, { zone }).observeWeek(LocalDate(2026, 12, 6)).first()
        val titles = view.plan.days.map { day -> day.blocks.map { it.entry.title } }
        assertEquals(listOf("Morning run", "CHEM 110 Lecture"), titles[1])
        assertEquals(listOf("MATH 140", "Made-up dentist", "Made-up café shift"), titles[2])
        assertEquals(listOf(WeekBlockKind.Regular, WeekBlockKind.Event, WeekBlockKind.Work), view.plan.days[2].blocks.map { it.entry.kind })
        assertEquals(listOf("Club fair"), view.plan.days[3].strip.map { it.title })
        assertTrue(view.plan.days[4].blocks.any { it.entry.title == "Essay draft due" && it.entry.kind == WeekBlockKind.Marker })
        assertTrue(view.plan.days[5].blocks.any { it.entry.title == "CHEM 110 Exam 2" })
        assertEquals(listOf(WeekDemo.CALENDAR, "CHEM 110", "MATH 140", "Personal"), view.filters.map { it.name })
        assertTrue(view.plan.days[3].free.isNotEmpty())
      }
    } finally {
      db.close()
    }
  }
}
