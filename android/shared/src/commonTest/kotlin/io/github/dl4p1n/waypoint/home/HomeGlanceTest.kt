package io.github.dl4p1n.waypoint.home

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.waiting.Waiting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** Home's shared picks and words, with the answers the Android app's HomeSummaryTest gives. Made-up items; Dec 8 2026 is a Tuesday. */
class HomeGlanceTest {
  private val today = LocalDate(2026, 12, 8)
  private val zone = TimeZone.of("America/Chicago")

  private fun item(id: Long, title: String, due: String? = null, time: String? = null, kind: ItemKind = ItemKind.Task, done: Boolean = false) =
    ItemEntity(id = id, kind = kind.name, title = title, dueDate = due, dueTime = time, done = done)

  private fun wait(itemId: Long, followUp: LocalDate) =
    Waiting(itemId, "Hear back", "Ms. Example", null, LocalDateTime(2026, 12, 1, 9, 0), followUp)

  @Test
  fun upNextKeepsToTheNextWeekInToDosOrder() {
    val items =
      listOf(
        item(1, "Someday"),
        item(2, "Far off", "2026-12-16"),
        item(3, "Week out", "2026-12-15"),
        item(4, "Late", "2026-12-01"),
        item(5, "Today at 3", "2026-12-08", "15:00"),
        item(6, "Today", "2026-12-08"),
        item(7, "Done today", "2026-12-08", done = true),
        item(8, "Milk", "2026-12-08", kind = ItemKind.Shopping),
        ItemEntity(id = 9, kind = "Task", title = "A step", dueDate = "2026-12-08", parentItemId = 6),
      )
    assertEquals(listOf("Late", "Today at 3", "Today"), HomeGlance.upNext(items, today).map { it.title })
    assertEquals(listOf("Late", "Today at 3", "Today", "Week out"), HomeGlance.upNext(items, today, limit = 10).map { it.title })
  }

  @Test
  fun aWaitStaysOutUntilItsDay() {
    val items = listOf(item(1, "Hear back about the made-up form", "2026-12-08"), item(2, "Plain", "2026-12-09"))
    assertEquals(listOf("Plain"), HomeGlance.upNext(items, today, mapOf(1L to wait(1, LocalDate(2026, 12, 10)))).map { it.title })
    assertEquals(listOf("Hear back about the made-up form", "Plain"), HomeGlance.upNext(items, today, mapOf(1L to wait(1, today))).map { it.title })
  }

  @Test
  fun theDayMovesOnWithTheClock() {
    val items = listOf(item(1, "Tomorrow's", "2026-12-09"))
    assertEquals(0, HomeGlance.leftToday(items, today))
    assertEquals(1, HomeGlance.leftToday(items, LocalDate(2026, 12, 9)))
    assertEquals(1, HomeGlance.overdue(items, LocalDate(2026, 12, 10)))
  }

  @Test
  fun subLineSaysOnlyWhatsThere() {
    assertEquals("Nothing left today", HomeGlance.subLine(0, 0, 0))
    assertEquals("2 left today  ·  1 overdue", HomeGlance.subLine(2, 1, 0))
    assertEquals("1 left today  ·  3 payments to sort out", HomeGlance.subLine(1, 0, 3))
    assertEquals("Nothing left today  ·  1 overdue  ·  1 payment to sort out", HomeGlance.subLine(0, 1, 1))
  }

  @Test
  fun nextTimedIsTodaysNextTime() {
    val items = listOf(item(1, "Gone by", "2026-12-08", "09:00"), item(2, "Later", "2026-12-08", "16:00"), item(3, "Soon", "2026-12-08", "13:00"), item(4, "Tomorrow", "2026-12-09", "08:00"))
    assertEquals("Soon", HomeGlance.nextTimed(items, LocalDateTime(2026, 12, 8, 12, 0))?.title)
    // One starting this minute still counts.
    assertEquals("Soon", HomeGlance.nextTimed(items, LocalDateTime(2026, 12, 8, 13, 0, 30))?.title)
    assertNull(HomeGlance.nextTimed(items, LocalDateTime(2026, 12, 8, 17, 0)))
  }

  private fun commitment(title: String, start: LocalDateTime, type: EventType = EventType.Class, travel: Int = 0) =
    Commitment(start.toInstant(zone), start.toInstant(zone), title, type, CommitmentSource.Regular, "entry", travelMinutes = travel, leaveAlerts = travel > 0)

  @Test
  fun theSoonerOfTheCalendarAndToDoWins() {
    val now = LocalDateTime(2026, 12, 8, 12, 0)
    val items = listOf(item(1, "Made-up dentist", "2026-12-08", "14:00"))
    val tomorrow = commitment("CS 101", LocalDateTime(2026, 12, 9, 9, 0))
    assertEquals(NextUp(LocalDateTime(2026, 12, 8, 14, 0), "2:00 PM", "next: Made-up dentist"), HomeGlance.next(tomorrow, items, now, zone))

    val soon = commitment("CS 101", LocalDateTime(2026, 12, 8, 13, 0), travel = 20)
    assertEquals(NextUp(LocalDateTime(2026, 12, 8, 13, 0), "1:00 PM", "next: CS 101  ·  leave by 12:40 PM"), HomeGlance.next(soon, items, now, zone))

    assertEquals("next: CS 101, tomorrow", HomeGlance.next(tomorrow, emptyList(), now, zone)?.label)
    assertEquals("next: Made-up shift, Friday", HomeGlance.next(commitment("Made-up shift", LocalDateTime(2026, 12, 11, 9, 0), EventType.Shift, 20), emptyList(), now, zone)?.label)
    assertNull(HomeGlance.next(null, emptyList(), now, zone))
  }

  @Test
  fun aTieGoesToTheCalendar() {
    val now = LocalDateTime(2026, 12, 8, 12, 0)
    val items = listOf(item(1, "Made-up call", "2026-12-08", "13:00"))
    assertEquals("next: CS 101", HomeGlance.next(commitment("CS 101", LocalDateTime(2026, 12, 8, 13, 0)), items, now, zone)?.label)
  }
}
