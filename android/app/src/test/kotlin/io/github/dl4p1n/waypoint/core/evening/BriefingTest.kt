package io.github.dl4p1n.waypoint.core.evening

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The morning briefing and the Sunday summary, built on the phone as the PC's Briefing. Dec 7 2026 is a Monday. */
class BriefingTest {
  private val monday = LocalDate.of(2026, 12, 7)
  private var next = 1L

  private fun item(kind: ItemKind, title: String, date: LocalDate, time: LocalTime? = null, parent: Long? = null) =
    Item(id = next++, kind = kind, title = title, dueDate = date, dueTime = time, parentItemId = parent)

  @Test
  fun the_morning_briefing_lists_classes_then_today_and_tomorrow() {
    val items =
      listOf(
        item(ItemKind.Event, "Made up meeting", monday, LocalTime.of(15, 0)),
        item(ItemKind.Reminder, "Call the made up shop", monday, LocalTime.of(10, 0)),
        item(ItemKind.Task, "Water plants", monday),
        item(ItemKind.Task, "A step", monday, parent = 1),
        item(ItemKind.Deadline, "Made up essay", monday.plusDays(1)),
      )
    val text = Briefing.build(monday.atTime(7, 30), items, listOf(BriefingClass("CS 101", LocalTime.of(9, 30))))
    assertEquals(
      "Class: CS 101 at 9:30 AM\n" +
        "Scheduled today: Call the made up shop at 10:00 AM, Made up meeting at 3:00 PM\n" +
        "Due today: Water plants\n" +
        "Due tomorrow: Made up essay",
      text,
    )
  }

  @Test
  fun a_long_line_names_three_and_counts_the_rest_and_an_empty_day_says_so() {
    val items = (1..5).map { item(ItemKind.Task, "Made up task $it", monday) }
    assertEquals("Due today: Made up task 1, Made up task 2, Made up task 3, and 2 more", Briefing.build(monday.atTime(8, 0), items, emptyList()))
    assertEquals("Nothing on the schedule today.", Briefing.build(monday.atTime(8, 0), emptyList(), emptyList()))
  }

  @Test
  fun the_sunday_summary_covers_the_week_ahead() {
    val sunday = monday.minusDays(1)
    val items =
      listOf(
        item(ItemKind.Exam, "Made up midterm", monday.plusDays(3)),
        item(ItemKind.Deadline, "Made up lab", monday.plusDays(1)),
        item(ItemKind.Deadline, "Made up essay", monday.plusDays(1)),
        item(ItemKind.Task, "Not counted", monday.plusDays(1)),
        item(ItemKind.Deadline, "Too far", monday.plusDays(8)),
      )
    assertEquals(
      "Exams: Made up midterm (Thu)\nDeadlines: 2\nBusiest day: Tuesday (2 due)\nGet ahead on: Made up midterm",
      Briefing.buildWeek(sunday.atTime(18, 0), items),
    )
    assertEquals("Nothing due in the week ahead.", Briefing.buildWeek(sunday.atTime(18, 0), emptyList()))
  }

  @Test
  fun the_briefing_goes_once_a_morning_between_730_and_2() {
    assertFalse(Summaries.briefingDue(monday.atTime(7, 29), null, false))
    assertTrue(Summaries.briefingDue(monday.atTime(7, 30), null, false))
    assertFalse(Summaries.briefingDue(monday.atTime(7, 30), monday, false))
    assertFalse(Summaries.briefingDue(monday.atTime(14, 0), null, false))
    assertFalse(Summaries.briefingDue(monday.atTime(8, 0), null, quiet = true))
    assertEquals(monday.atTime(7, 30), Summaries.nextBriefing(monday.atTime(6, 0), null))
    assertEquals(monday.plusDays(1).atTime(7, 30), Summaries.nextBriefing(monday.atTime(7, 30), monday))
  }

  @Test
  fun the_sunday_summary_goes_sunday_evening_or_monday_morning() {
    val sunday = monday.minusDays(1)
    assertEquals(DayOfWeek.SUNDAY, sunday.dayOfWeek)
    assertFalse(Summaries.weekDue(sunday.atTime(17, 59), null, false))
    assertTrue(Summaries.weekDue(sunday.atTime(18, 0), null, false))
    assertTrue(Summaries.weekDue(monday.atTime(11, 59), null, false))
    assertFalse(Summaries.weekDue(monday.atTime(11, 59), sunday, false))
    assertFalse(Summaries.weekDue(monday.atTime(12, 0), null, false))
    assertEquals(sunday, Summaries.weekOf(monday))
    assertEquals(monday.plusDays(6).atTime(18, 0), Summaries.nextWeek(sunday.atTime(18, 0)))
    assertEquals(sunday.atTime(18, 0), Summaries.nextWeek(sunday.atTime(9, 0)))
  }
}
