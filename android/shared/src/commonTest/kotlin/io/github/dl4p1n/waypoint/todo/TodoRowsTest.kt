package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.waiting.Waiting
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** To do's shared rules, with the answers the Android app's ItemGroups and ItemMarks give for the same rows. */
class TodoRowsTest {
  // A Tuesday.
  private val today = LocalDate(2026, 12, 8)

  private fun item(id: Long, title: String, kind: ItemKind = ItemKind.Task, due: String? = null, time: String? = null, done: Boolean = false, doneAt: String? = null) =
    ItemEntity(id = id, kind = kind.name, title = title, dueDate = due, dueTime = time, done = done, doneAt = doneAt)

  @Test
  fun dayLabelsReadAsOnThePc() {
    assertEquals("No date", TodoRows.dayLabel(null, today))
    assertEquals("Overdue", TodoRows.dayLabel(LocalDate(2026, 12, 1), today))
    assertEquals("Today", TodoRows.dayLabel(today, today))
    assertEquals("Tomorrow", TodoRows.dayLabel(LocalDate(2026, 12, 9), today))
    assertEquals("Sunday", TodoRows.dayLabel(LocalDate(2026, 12, 13), today))
    assertEquals("Tue, Dec 15", TodoRows.dayLabel(LocalDate(2026, 12, 15), today))
  }

  @Test
  fun wordsForDatesAndTimes() {
    assertEquals("Tuesday, December 8", TodoWords.topDate(today))
    assertEquals("2:30 PM", TodoWords.time(LocalTime(14, 30)))
    assertEquals("12:00 AM", TodoWords.time(LocalTime(0, 0)))
    assertEquals("12:05 PM", TodoWords.time(LocalTime(12, 5)))
    assertEquals("Every week", TodoWords.repeatLabel("Week/1/"))
    assertEquals("Every 2 months", TodoWords.repeatLabel("Month/2/15"))
    assertNull(TodoWords.repeatLabel(null))
  }

  @Test
  fun groupsByDayWithScheduledFirst() {
    val rows =
      listOf(
        item(1, "No date thing"),
        item(2, "Essay", ItemKind.Deadline, due = "2026-12-08"),
        item(3, "Lecture", ItemKind.Event, due = "2026-12-08", time = "09:00"),
        item(4, "Late thing", due = "2026-12-01"),
        item(5, "Early task", due = "2026-12-08", time = "07:00"),
        item(6, "Shopping", ItemKind.Shopping),
        item(7, "Old done", due = "2026-11-01", done = true, doneAt = "2026-11-01T10:00:00"),
        item(8, "Done today", due = "2026-12-08", done = true, doneAt = "2026-12-08T08:00:00"),
      )
    val groups = TodoRows.byDay(TodoRows.visible(rows, today, hideDone = false), today)
    assertEquals(listOf("Overdue", "Today", "No date"), groups.map { it.label })
    val todayGroup = groups[1]
    assertEquals(listOf("Lecture"), todayGroup.scheduled.map { it.title })
    // Open before done, then timed before timeless.
    assertEquals(listOf("Early task", "Essay", "Done today"), todayGroup.todo.map { it.title })
    assertTrue(todayGroup.showsTodoHeading)
    assertEquals(1, TodoRows.doneCount(rows, today))
    assertEquals("Hide 1 done", TodoRows.hideDoneLabel(1))

    val hidden = TodoRows.visible(rows, today, hideDone = true)
    assertFalse(hidden.any { it.done })
  }

  @Test
  fun detailsAndMarks() {
    val event = item(1, "Study group", ItemKind.Event, due = "2026-12-08", time = "14:30").copy(endTime = "16:00")
    assertEquals("Event  ·  2:30 PM to 4:00 PM", TodoRows.rowDetail(event))
    assertEquals("", TodoRows.rowDetail(item(2, "Plain")))
    assertEquals(TodoMark.Urgent, TodoRows.mark(item(3, "Due", due = "2026-12-08"), today))
    assertEquals(TodoMark.Soon, TodoRows.mark(item(4, "Exam", ItemKind.Exam, due = "2026-12-10"), today))
    assertEquals(TodoMark.School, TodoRows.mark(item(5, "Exam later", ItemKind.Exam, due = "2026-12-20"), today))
    assertEquals(TodoMark.Overdue, TodoRows.mark(item(6, "Overdue", due = "2026-12-01"), today))
    assertTrue(TodoMark.Overdue.standsOut && TodoMark.Urgent.standsOut && TodoMark.Soon.standsOut)
    assertFalse(TodoMark.School.standsOut || TodoMark.Personal.standsOut)
    assertTrue(TodoRows.canFinishHere(item(7, "Repeats").copy(recurrence = "Week/1/")))
    assertFalse(TodoRows.canFinishHere(item(8, "Dose").copy(recurrence = "Day/1/", dose = true)))
  }

  @Test
  fun rowsAreReadAsOneWithTheirBarSaid() {
    assertEquals("Overdue", TodoRows.markMeaning(TodoMark.Overdue))
    assertEquals("Due today", TodoRows.markMeaning(TodoMark.Urgent))
    assertEquals("Exam in the next 3 days", TodoRows.markMeaning(TodoMark.Soon))
    assertNull(TodoRows.markMeaning(TodoMark.School))
    assertNull(TodoRows.markMeaning(TodoMark.Personal))
    assertEquals(
      "Study group, Event, 2:30 PM to 4:00 PM, Weekly, Due today",
      TodoRows.spokenName("Study group", "Event  ·  2:30 PM to 4:00 PM  ·  Weekly", null, TodoMark.Urgent),
    )
    assertEquals("Essay, Mon, Dec 7, Overdue", TodoRows.spokenName("Essay", "", "Mon, Dec 7", TodoMark.Overdue))
    assertEquals("Plain", TodoRows.spokenName("Plain", null, " ", TodoMark.Personal))
  }

  @Test
  fun aWaitNotDueYetStaysOffToDoUntilItsDay() {
    val groups = TodoRows.byDay(listOf(item(1, "Hear back about the made-up form", due = "2026-12-08"), item(2, "Plain", due = "2026-12-08"), item(3, "Alone", due = "2026-12-09")), today)
    fun wait(id: Long, day: LocalDate, replied: Boolean = false) =
      Waiting(id, "x", "Ms. Example", null, LocalDateTime(2026, 12, 1, 9, 0), day, repliedAt = if (replied) LocalDateTime(2026, 12, 7, 9, 0) else null)
    val later = LocalDate(2026, 12, 11)
    val shown = TodoRows.withoutQuietWaits(groups, mapOf(1L to wait(1, later), 3L to wait(3, later)), today)
    // Tomorrow had only the quiet wait, so its heading goes too.
    assertEquals(listOf("Today" to listOf("Plain")), shown.map { it.label to it.rows.map(ItemEntity::title) })
    // Its day came, or they wrote back: it shows again.
    assertEquals(groups, TodoRows.withoutQuietWaits(groups, mapOf(1L to wait(1, today), 3L to wait(3, later, replied = true)), today))
    assertEquals(groups, TodoRows.withoutQuietWaits(groups, emptyMap(), today))
  }
}
