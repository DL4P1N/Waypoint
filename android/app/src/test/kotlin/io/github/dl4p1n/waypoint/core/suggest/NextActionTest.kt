package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up items on a fixed Monday morning, the same cases as the PC's NextActionTests. */
internal object Made {
  val now: LocalDateTime = LocalDateTime.of(2026, 11, 9, 10, 0)
  val today: LocalDate = now.toLocalDate()
  private var next = 1L

  fun item(
    title: String,
    kind: ItemKind = ItemKind.Task,
    inDays: Int? = 0,
    at: LocalTime? = null,
    parent: Item? = null,
    recurs: Recurrence? = null,
  ) = Item(next++, kind, title, dueDate = inDays?.let { today.plusDays(it.toLong()) }, dueTime = at, parentItemId = parent?.id, recurrence = recurs)

  fun withSteps(parent: Item, count: Int): List<Item> =
    listOf(parent) + (1..count).map { item("${parent.title} step $it", parent.kind, parent.dueDate?.let { d -> (d.toEpochDay() - today.toEpochDay()).toInt() }, parent = parent) }
}

class NextActionTest {
  private val now = Made.now
  private val today = Made.today

  private fun item(title: String, kind: ItemKind = ItemKind.Task, inDays: Int? = 0, at: LocalTime? = null, parent: Item? = null, recurs: Recurrence? = null) =
    Made.item(title, kind, inDays, at, parent, recurs)

  private fun pick(open: List<Item>, busy: List<Busy> = emptyList(), at: LocalDateTime = now, skipped: Set<String> = emptySet()) =
    NextAction.pick(open, busy, at, skipped)

  private fun at(hour: Int, minute: Int, label: String = "class", length: Long = 60): Busy {
    val starts = today.atTime(hour, minute)
    return Busy(starts, starts.plusMinutes(length), label)
  }

  @Test fun suggests_nothing_when_nothing_is_open() = assertNull(pick(emptyList()))

  @Test
  fun picks_what_is_due_soonest_when_sizes_match() {
    assertEquals("Sooner task", pick(listOf(item("Later task", inDays = 3), item("Sooner task", inDays = 1)))!!.item.title)
  }

  @Test
  fun an_exam_with_more_left_to_prepare_beats_a_task_due_sooner() {
    val exam = item("Calc exam", ItemKind.Exam, 3, LocalTime.of(9, 0))
    assertEquals("Calc exam", pick(listOf(item("Email advisor", inDays = 2), exam))!!.item.title)
  }

  @Test
  fun more_steps_left_makes_a_deadline_more_pressing() {
    val big = Made.withSteps(item("Lab report", ItemKind.Deadline, 4), 12)
    val small = Made.withSteps(item("Reading quiz", ItemKind.Deadline, 4), 2)
    assertEquals("Lab report", pick(small + big)!!.item.title)
  }

  @Test
  fun on_the_same_day_the_one_with_more_work_left_goes_first() {
    assertEquals("Paper", pick(listOf(item("Small task", inDays = 1), item("Paper", ItemKind.Deadline, 1)))!!.item.title)
  }

  @Test
  fun on_the_same_day_an_earlier_time_goes_first() {
    val evening = item("Evening", inDays = 1, at = LocalTime.of(20, 0))
    val morning = item("Morning", inDays = 1, at = LocalTime.of(8, 0))
    assertEquals("Morning", pick(listOf(evening, morning))!!.item.title)
  }

  @Test
  fun items_with_no_date_come_last_but_are_still_suggested() {
    val undated = item("Someday", inDays = null)
    assertEquals("Next week", pick(listOf(undated, item("Next week", inDays = 8)))!!.item.title)
    assertEquals("No due date", pick(listOf(undated))!!.reason)
  }

  @Test
  fun late_items_say_overdue_and_give_way_to_work_that_is_pressing() {
    val late = item("Old task", inDays = -20)
    val exam = item("Exam tomorrow", ItemKind.Exam, 1, LocalTime.of(9, 0))
    assertEquals("Exam tomorrow", pick(listOf(late, exam))!!.item.title)
    assertEquals("Overdue", pick(listOf(late))!!.reason)
    assertEquals("Today task", pick(listOf(late, item("Today task")))!!.item.title)
    assertEquals("Yesterday", pick(listOf(late, item("Yesterday", inDays = -1)))!!.item.title)
  }

  @Test
  fun ties_are_settled_the_same_way_every_time() {
    val a = item("A", inDays = 1)
    val b = item("B", inDays = 1)
    assertEquals(pick(listOf(a, b))!!.item, pick(listOf(b, a))!!.item)
  }

  @Test
  fun steps_reminders_events_shopping_and_repeating_items_are_never_the_pick() {
    val parent = item("Parent", ItemKind.Deadline, 2)
    val open =
      listOf(
        item("Reminder", ItemKind.Reminder),
        item("Event", ItemKind.Event, 0, LocalTime.of(18, 0)),
        item("Shopping", ItemKind.Shopping),
        item("Weekly chore", recurs = Recurrence(RecurrenceUnit.Week)),
        item("A step", parent = parent),
      )
    assertNull(pick(open))
    assertEquals("Parent", pick(open + parent)!!.item.title)
    assertNull(pick(listOf(item("Done already").copy(done = true))))
  }

  @Test
  fun an_exam_that_has_started_is_past_preparing_for() {
    val started = item("Midterm", ItemKind.Exam, 0, LocalTime.of(9, 30))
    assertNull(pick(listOf(started)))
    assertEquals("Midterm", pick(listOf(started), at = today.atTime(8, 0))!!.item.title)
  }

  @Test
  fun only_what_fits_before_the_next_commitment_is_suggested() {
    val paper = item("Paper", ItemKind.Deadline, 1)
    val email = item("Email advisor", inDays = 3)
    assertNull(pick(listOf(paper), listOf(at(10, 30))))
    val small = pick(listOf(paper, email), listOf(at(10, 30)))!!
    assertEquals("Email advisor", small.item.title)
    assertEquals("Due Thursday, fits before class", small.reason)
    assertEquals("Due tomorrow, 3 steps left, fits before class", pick(Made.withSteps(item("Paper", ItemKind.Deadline, 1), 3), listOf(at(10, 30)))!!.reason)
  }

  @Test
  fun nothing_is_suggested_during_a_commitment_or_too_short_a_gap() {
    val task = item("Email advisor")
    assertNull(pick(listOf(task), listOf(at(9, 30))))
    assertNull(pick(listOf(task), listOf(at(10, 15))))
    assertEquals("Paper", pick(listOf(item("Paper", ItemKind.Deadline, 1)), listOf(at(8, 0)))!!.item.title)
  }

  @Test
  fun only_a_near_commitment_is_named_and_only_the_soonest_limits() {
    val paper = item("Paper", ItemKind.Deadline, 1)
    assertEquals("Due tomorrow", pick(listOf(paper), listOf(at(16, 0)))!!.reason)
    assertNull(pick(listOf(paper), listOf(at(16, 0), at(10, 40, "work"))))
    assertEquals("Due tomorrow, fits before work", pick(listOf(paper), listOf(at(16, 0), at(13, 0, "work")))!!.reason)
  }

  @Test
  fun skipped_items_give_way_to_the_next_suggestion() {
    val first = item("First")
    val second = item("Second", inDays = 1)
    assertEquals("Second", pick(listOf(first, second), skipped = setOf(ItemRefs.of(first)))!!.item.title)
    assertNull(pick(listOf(first, second), skipped = setOf(ItemRefs.of(first), ItemRefs.of(second))))
  }

  @Test
  fun the_reason_says_when_in_plain_words() {
    fun reason(kind: ItemKind, inDays: Int) = pick(listOf(item("Thing", kind, inDays, if (kind == ItemKind.Exam) LocalTime.of(9, 0) else null)))!!.reason
    assertEquals("Due today", reason(ItemKind.Deadline, 0))
    assertEquals("Due tomorrow", reason(ItemKind.Deadline, 1))
    assertEquals("Due Friday", reason(ItemKind.Deadline, 4))
    assertEquals("Due Wed, Nov 18", reason(ItemKind.Deadline, 9))
    assertEquals("Exam tomorrow", reason(ItemKind.Exam, 1))
    assertEquals("Exam Wednesday", reason(ItemKind.Exam, 2))
  }

  @Test
  fun steps_left_are_counted_without_the_done_ones() {
    assertEquals("Due Wednesday, 1 step left", pick(Made.withSteps(item("Thing", ItemKind.Deadline, 2), 1))!!.reason)
    val three = Made.withSteps(item("Thing", ItemKind.Deadline, 2), 3).toMutableList()
    three[1] = three[1].copy(done = true)
    assertEquals("Due Wednesday, 2 steps left", pick(three)!!.reason)
  }

  @Test
  fun commitments_come_from_timed_events_exams_and_bedtime() {
    val dentist = item("Dentist", ItemKind.Event, 0, LocalTime.of(15, 0)).copy(endTime = LocalTime.of(16, 30))
    val exam = item("Midterm", ItemKind.Exam, 1, LocalTime.of(9, 0))
    val assignment = item("Homework", ItemKind.Deadline, 0, LocalTime.of(23, 59))
    val reminder = item("Call home", ItemKind.Reminder, 0, LocalTime.of(12, 0))
    val long = item("Advising appointment with the department chair", ItemKind.Event, 0, LocalTime.of(11, 0))
    val early = item("Breakfast meeting", ItemKind.Event, 0, LocalTime.of(7, 0))
    val bed = today.atTime(23, 30)

    val found = NextAction.commitments(now, listOf(dentist, exam, assignment, reminder, long, early), bedtime = bed)

    assertEquals(
      listOf(today.atTime(11, 0) to "the next event", today.atTime(15, 0) to "Dentist", bed to "bed", today.plusDays(1).atTime(9, 0) to "the exam"),
      found.map { it.starts to it.label },
    )
    assertEquals(today.atTime(16, 30), found[1].ends)
  }

  @Test
  fun skipped_refs_last_only_for_the_day() {
    var stored = NextAction.addSkipped(null, today, "item:3")
    stored = NextAction.addSkipped(stored, today, "item:7")
    stored = NextAction.addSkipped(stored, today, "item:3")
    assertEquals(setOf("item:3", "item:7"), NextAction.readSkipped(stored, today))
    assertEquals("2026-11-09|item:3,item:7", stored)
    assertTrue(NextAction.readSkipped(stored, today.plusDays(1)).isEmpty())
    assertEquals("2026-11-10|item:9", NextAction.addSkipped(stored, today.plusDays(1), "item:9"))
    listOf(null, "", "garbage", "2026-11-09").forEach { assertTrue(NextAction.readSkipped(it, today).isEmpty()) }
  }

  @Test
  fun while_something_is_going_the_busy_line_says_until_when() {
    val work = listOf(Busy(now.minusHours(1), now.plusHours(7), "work"))
    assertEquals("Work until 5:00 PM. A suggestion will be here after.", NextAction.busyLine(work, now))
    assertEquals(
      "Study group until 11:25 AM. A suggestion will be here after.",
      NextAction.busyLine(listOf(Busy(now.minusMinutes(5), now.plusMinutes(85), "study group")), now),
    )
    assertNull(NextAction.busyLine(listOf(Busy(now.minusHours(1), now.plusHours(7), "bed")), now))
    assertNull(NextAction.busyLine(listOf(Busy(now.plusHours(1), now.plusHours(2), "class")), now))
    assertNull(pick(listOf(item("paper", inDays = 1)), work))
  }
}
