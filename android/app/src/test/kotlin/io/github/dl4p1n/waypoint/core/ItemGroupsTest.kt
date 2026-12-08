package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemGroupsTest {
  private val sunday = LocalDate.of(2026, 11, 1)

  private fun item(id: Long, title: String, date: LocalDate?, time: LocalTime? = null, done: Boolean = false) =
    Item(id, ItemKind.Task, title, date, time, done = done, doneAt = if (done) sunday.atTime(8, 0) else null)

  @Test
  fun labels_days_relative_to_today() {
    val cases = mapOf(-1L to "Overdue", -30L to "Overdue", 0L to "Today", 1L to "Tomorrow", 2L to "Tuesday", 6L to "Saturday", 7L to "Sun, Nov 8")
    cases.forEach { (offset, expected) -> assertEquals(expected, ItemGroups.dayLabel(sunday.plusDays(offset), sunday)) }
  }

  @Test
  fun items_without_a_date_get_their_own_label() {
    assertEquals("No date", ItemGroups.dayLabel(null, sunday))
  }

  @Test
  fun groups_items_by_day_in_order() {
    val groups = ItemGroups.byDay(listOf(item(1, "a", sunday), item(2, "b", sunday), item(3, "c", sunday.plusDays(1)), item(4, "d", null)), sunday)

    assertEquals(listOf("Today", "Tomorrow", "No date"), groups.map { it.label })
    assertEquals(2, groups[0].rows.size)
  }

  @Test
  fun no_date_comes_last_and_overdue_first() {
    val groups =
      ItemGroups.byDay(
        listOf(item(1, "someday", null), item(2, "next week", sunday.plusDays(9)), item(3, "late", sunday.minusDays(3)), item(4, "now", sunday)),
        sunday,
      )

    assertEquals(listOf("Overdue", "Today", "Tue, Nov 10", "No date"), groups.map { it.label })
  }

  @Test
  fun overdue_is_one_group_however_late() {
    val groups = ItemGroups.byDay(listOf(item(1, "a", sunday.minusDays(1)), item(2, "b", sunday.minusDays(40))), sunday)

    assertEquals(listOf("Overdue"), groups.map { it.label })
    assertEquals(listOf("b", "a"), groups[0].rows.map { it.item.title })
  }

  @Test
  fun within_a_day_open_comes_before_done_then_by_time_with_timeless_last_then_by_id() {
    val items =
      listOf(
        item(1, "no time", sunday),
        item(2, "done early", sunday, LocalTime.of(7, 0), done = true),
        item(3, "afternoon", sunday, LocalTime.of(15, 0)),
        item(4, "morning", sunday, LocalTime.of(9, 30)),
        item(5, "also no time", sunday),
      )

    val order = ItemGroups.byDay(items, sunday).single().rows.map { it.item.title }

    assertEquals(listOf("morning", "afternoon", "no time", "also no time", "done early"), order)
  }

  @Test
  fun steps_sit_under_their_parent() {
    val parent = item(1, "essay", sunday)
    val step = item(2, "outline", null).copy(parentItemId = 1)

    val groups = ItemGroups.byDay(listOf(parent, step), sunday)

    assertEquals(listOf("Today"), groups.map { it.label })
    assertEquals(listOf("outline"), groups.single().rows.single().steps.map { it.title })
  }

  @Test
  fun done_items_stay_while_their_date_is_today_or_later() {
    val now = sunday.atTime(12, 0)
    val today = now.toLocalDate()
    val doneLongAgo = sunday.minusDays(10).atTime(9, 0)

    assertTrue(ItemGroups.showsWhenDone(item(1, "a", sunday).copy(done = true, doneAt = doneLongAgo), today))
    assertTrue(ItemGroups.showsWhenDone(item(2, "b", sunday.plusDays(3)).copy(done = true, doneAt = doneLongAgo), today))
    assertFalse(ItemGroups.showsWhenDone(item(3, "c", sunday.minusDays(2)).copy(done = true, doneAt = doneLongAgo), today))
  }

  @Test
  fun done_items_stay_while_done_since_yesterday_began() {
    val yesterdayEarly = sunday.minusDays(1).atTime(0, 0)
    val twoDaysAgo = sunday.minusDays(2).atTime(23, 59)

    assertTrue(ItemGroups.showsWhenDone(item(1, "a", null).copy(done = true, doneAt = yesterdayEarly), sunday))
    assertFalse(ItemGroups.showsWhenDone(item(2, "b", null).copy(done = true, doneAt = twoDaysAgo), sunday))
    assertTrue(ItemGroups.showsWhenDone(item(3, "c", sunday.minusDays(5)).copy(done = true, doneAt = yesterdayEarly), sunday))
  }

  @Test
  fun deleted_items_never_show() {
    val deleted = item(1, "a", sunday).copy(done = true, doneAt = sunday.atTime(9, 0), canceled = true)

    assertFalse(ItemGroups.showsWhenDone(deleted, sunday))
    assertTrue(ItemGroups.visible(listOf(deleted), sunday, hideDone = false).isEmpty())
  }

  @Test
  fun hide_done_hides_them_and_says_how_many() {
    val items = listOf(item(1, "open", sunday), item(2, "done", sunday, done = true), item(3, "also done", null, done = true))

    assertEquals(3, ItemGroups.visible(items, sunday, hideDone = false).size)
    assertEquals(listOf("open"), ItemGroups.visible(items, sunday, hideDone = true).map { it.title })
    assertEquals(2, ItemGroups.doneCount(items, sunday))
    assertEquals("Hide 2 done", ItemGroups.hideDoneLabel(2))
    assertEquals("Hide done", ItemGroups.hideDoneLabel(0))
  }

  @Test
  fun a_row_says_its_time_and_repeat_but_not_keep_reminding() {
    val item =
      item(1, "stretch", sunday, LocalTime.of(15, 30)).copy(recurrence = Recurrence(RecurrenceUnit.Day), repeatMinutes = 30)

    assertEquals("3:30 PM  ·  Every day", ItemGroups.rowDetail(item))
    assertEquals("", ItemGroups.rowDetail(item(2, "plain", null)))
  }

  @Test
  fun an_event_row_says_its_kind_and_when_it_ends() {
    val event = Item(1, ItemKind.Event, "Made up club night", sunday, LocalTime.of(14, 0), LocalTime.of(15, 0))

    assertEquals("Event  ·  2:00 PM to 3:00 PM", ItemGroups.rowDetail(event))
  }

  @Test
  fun reminders_and_exams_say_their_kind_and_tasks_and_deadlines_do_not() {
    val weekly = Recurrence(RecurrenceUnit.Week)
    assertEquals("Reminder  ·  6:00 PM  ·  Every week", ItemGroups.rowDetail(Item(1, ItemKind.Reminder, "Call home", sunday, LocalTime.of(18, 0), recurrence = weekly)))
    assertEquals("Exam", ItemGroups.rowDetail(Item(2, ItemKind.Exam, "Made up quiz", sunday)))
    assertEquals("11:59 PM", ItemGroups.rowDetail(Item(3, ItemKind.Deadline, "Essay", sunday, LocalTime.of(23, 59))))
    assertEquals("", ItemGroups.rowDetail(Item(4, ItemKind.Task, "Errand", sunday)))
  }

  @Test
  fun each_day_puts_scheduled_rows_first_then_to_dos() {
    val items =
      listOf(
        Item(1, ItemKind.Task, "errand", sunday, LocalTime.of(8, 0)),
        Item(2, ItemKind.Event, "dentist", sunday, LocalTime.of(14, 0)),
        Item(3, ItemKind.Reminder, "call", sunday, LocalTime.of(18, 0)),
        Item(4, ItemKind.Deadline, "essay", sunday, LocalTime.of(23, 59)),
      )

    val day = ItemGroups.byDay(items, sunday).single()

    assertEquals(listOf("dentist", "call"), day.scheduled.map { it.item.title })
    assertEquals(listOf("errand", "essay"), day.todo.map { it.item.title })
    assertEquals(listOf("dentist", "call", "errand", "essay"), day.rows.map { it.item.title })
    assertTrue(day.showsScheduledHeading)
    assertTrue(day.showsTodoHeading)
  }

  @Test
  fun the_to_do_heading_shows_only_beside_a_schedule() {
    val onlyTasks = ItemGroups.byDay(listOf(item(1, "errand", sunday)), sunday).single()
    val onlyScheduled = ItemGroups.byDay(listOf(Item(2, ItemKind.Exam, "quiz", sunday)), sunday).single()

    assertFalse(onlyTasks.showsScheduledHeading)
    assertFalse(onlyTasks.showsTodoHeading)
    assertTrue(onlyScheduled.showsScheduledHeading)
    assertFalse(onlyScheduled.showsTodoHeading)
  }

  @Test
  fun done_scheduled_rows_go_after_open_ones() {
    val items =
      listOf(
        Item(1, ItemKind.Reminder, "early done", sunday, LocalTime.of(7, 0), done = true, doneAt = sunday.atTime(7, 5)),
        Item(2, ItemKind.Reminder, "later", sunday, LocalTime.of(20, 0)),
      )

    assertEquals(listOf("later", "early done"), ItemGroups.byDay(items, sunday).single().scheduled.map { it.item.title })
  }

  @Test
  fun only_the_next_open_step_shows_with_how_many_more() {
    val steps =
      listOf(
        item(2, "outline", null, done = true).copy(parentItemId = 1),
        item(3, "draft", null).copy(parentItemId = 1),
        item(4, "edit", null).copy(parentItemId = 1),
        item(5, "hand in", null).copy(parentItemId = 1),
      )
    val row = ItemRow(item(1, "essay", sunday), steps)

    assertEquals(listOf("outline", "draft"), row.shownSteps.map { it.title })
    assertEquals("2 more after this", row.moreSteps)
    assertEquals("1 more after this", ItemRow(item(1, "essay", sunday), steps.take(3)).moreSteps)
    assertEquals(null, ItemRow(item(1, "essay", sunday), steps.take(2)).moreSteps)
    assertEquals(emptyList<Item>(), ItemRow(item(1, "essay", sunday)).shownSteps)
  }

  @Test
  fun a_row_is_spoken_with_its_detail_and_overdue() {
    val late = Item(1, ItemKind.Reminder, "Call home", sunday.minusDays(2), LocalTime.of(18, 0))

    assertEquals("Call home, Reminder, 6:00 PM, Overdue", ItemGroups.spokenName(late, sunday))
    assertEquals("Errand", ItemGroups.spokenName(Item(2, ItemKind.Task, "Errand", sunday), sunday))
  }
}
