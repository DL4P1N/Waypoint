package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ItemMarksTest {
  private val today = LocalDate.of(2026, 12, 8)

  private fun mark(kind: ItemKind, date: LocalDate?, recurring: Boolean = false, done: Boolean = false) =
    ItemMarks.of(Item(1, kind, "Made up", date, done = done, recurrence = if (recurring) Recurrence(RecurrenceUnit.Week) else null), today)

  @Test
  fun a_task_deadline_or_exam_due_today_is_urgent() {
    assertEquals(ItemMark.Urgent, mark(ItemKind.Task, today))
    assertEquals(ItemMark.Urgent, mark(ItemKind.Deadline, today))
    assertEquals(ItemMark.Urgent, mark(ItemKind.Exam, today))
  }

  @Test
  fun reminders_events_and_repeating_items_are_never_urgent() {
    assertEquals(ItemMark.Personal, mark(ItemKind.Reminder, today))
    assertEquals(ItemMark.Personal, mark(ItemKind.Event, today))
    assertEquals(ItemMark.Personal, mark(ItemKind.Task, today, recurring = true))
  }

  @Test
  fun an_exam_one_to_three_days_away_is_soon() {
    assertEquals(ItemMark.Soon, mark(ItemKind.Exam, today.plusDays(1)))
    assertEquals(ItemMark.Soon, mark(ItemKind.Exam, today.plusDays(3)))
    assertEquals(ItemMark.School, mark(ItemKind.Exam, today.plusDays(4)))
  }

  @Test
  fun other_deadlines_and_exams_are_schoolwork() {
    assertEquals(ItemMark.School, mark(ItemKind.Deadline, today.plusDays(1)))
    assertEquals(ItemMark.School, mark(ItemKind.Deadline, null))
  }

  @Test
  fun anything_open_past_its_date_is_overdue() {
    assertEquals(ItemMark.Overdue, mark(ItemKind.Task, today.minusDays(1)))
    assertEquals(ItemMark.Overdue, mark(ItemKind.Deadline, today.minusDays(3)))
    assertEquals(ItemMark.Overdue, mark(ItemKind.Exam, today.minusDays(1)))
    assertEquals(ItemMark.Overdue, mark(ItemKind.Reminder, today.minusDays(1), recurring = true))
    assertEquals(ItemMark.Personal, mark(ItemKind.Task, today.minusDays(1), done = true))
  }

  @Test
  fun only_due_today_overdue_and_soon_stand_out() {
    assertEquals(listOf(ItemMark.Urgent, ItemMark.Soon, ItemMark.Overdue), ItemMark.entries.filter(ItemMarks::standsOut))
  }

  @Test
  fun done_rows_are_plain() {
    assertEquals(ItemMark.Personal, mark(ItemKind.Deadline, today, done = true))
  }

  @Test
  fun each_mark_says_what_it_means_except_a_plain_one() {
    assertEquals("Due today", ItemMarks.describe(ItemMark.Urgent))
    assertEquals("Past its date", ItemMarks.describe(ItemMark.Overdue))
    assertEquals("Exam in the next 3 days", ItemMarks.describe(ItemMark.Soon))
    assertEquals("Schoolwork", ItemMarks.describe(ItemMark.School))
    assertNull(ItemMarks.describe(ItemMark.Personal))
  }
}
