package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The suggestion learns from what already happened, as the PC's SuggestionHabitsTests say. */
class SuggestionHabitsTest {
  private val now = Made.now
  private val today = Made.today

  private fun sittings(kind: ItemKind, onSteps: Boolean, vararg minutes: Double) =
    minutes.mapIndexed { index, length -> PastSitting(kind, onSteps, now.minusDays(1L + index), length) }

  private fun learn(sittings: List<PastSitting> = emptyList(), finishes: List<PastFinish> = emptyList(), answers: List<PastAnswer> = emptyList()) =
    SuggestionHabits.learn(sittings, finishes, answers, now)

  @Test
  fun with_no_history_every_size_is_the_starting_guess() {
    val habits = learn()
    assertEquals(NextAction.STEP_MINUTES, habits.stepMinutes)
    assertEquals(NextAction.TASK_MINUTES, habits.taskMinutes)
    assertEquals(NextAction.SITTING_MINUTES, habits.sittingMinutes)
    assertEquals(NextAction.DAY_MINUTES, habits.dayMinutes)
    assertEquals(0, habits.leadDays(ItemKind.Deadline))
    assertFalse(habits.isHardTime(now))
  }

  @Test
  fun five_sessions_are_enough_and_the_middle_one_counts() {
    assertNull(learn(sittings(ItemKind.Task, false, 30.0, 30.0, 30.0, 30.0)).learnedTaskMinutes)
    assertEquals(30, learn(sittings(ItemKind.Task, false, 30.0, 30.0, 30.0, 30.0, 30.0)).learnedTaskMinutes)
    // The median of 22, 24, 26, 28 and 170 is 26, which rounds to 25.
    assertEquals(25, learn(sittings(ItemKind.Task, false, 22.0, 24.0, 170.0, 26.0, 28.0)).learnedTaskMinutes)
  }

  @Test
  fun learned_sizes_stay_inside_their_bounds() {
    val habits =
      learn(
        sittings(ItemKind.Task, false, 90.0, 90.0, 90.0, 90.0, 90.0) +
          sittings(ItemKind.Deadline, false, 5.0, 5.0, 5.0, 5.0, 5.0) +
          sittings(ItemKind.Deadline, true, 120.0, 120.0, 120.0, 120.0, 120.0)
      )
    assertEquals(SuggestionHabits.TASK_BOUNDS.last, habits.learnedTaskMinutes)
    assertEquals(SuggestionHabits.SITTING_BOUNDS.first, habits.learnedSittingMinutes)
    assertEquals(SuggestionHabits.STEP_BOUNDS.last, habits.learnedStepMinutes)
  }

  @Test
  fun sessions_left_running_started_by_mistake_or_too_old_are_left_out() {
    val old = (0 until 5).map { PastSitting(ItemKind.Task, false, now.minusDays(SuggestionHabits.LOOK_BACK_DAYS + 1 + it), 30.0) }
    assertNull(learn(old + sittings(ItemKind.Task, false, 1.0, 2.0, 200.0, 240.0, 500.0)).learnedTaskMinutes)
  }

  @Test
  fun a_day_holds_what_the_user_usually_gets_through_in_one() {
    val sittings =
      (1L..5L).flatMap { day ->
        listOf(
          PastSitting(ItemKind.Task, false, today.minusDays(day).atTime(14, 0), 45.0),
          PastSitting(ItemKind.Task, false, today.minusDays(day).atTime(19, 0), 45.0),
        )
      }
    assertEquals(90, learn(sittings).dayMinutes)
  }

  @Test
  fun a_kind_usually_checked_off_late_gets_a_day_of_lead_and_half_late_is_not_enough() {
    val late = (1L..3L).map { PastFinish(ItemKind.Deadline, today.minusDays(10 + it), today.minusDays(8 + it)) }
    val onTime = (1L..2L).map { PastFinish(ItemKind.Deadline, today.minusDays(it), today.minusDays(it)) }
    val tasks = (1L..5L).map { PastFinish(ItemKind.Task, today.minusDays(it), today.minusDays(it + 1)) }
    val habits = learn(finishes = late + onTime + tasks)
    assertEquals(1, habits.leadDays(ItemKind.Deadline))
    assertEquals(0, habits.leadDays(ItemKind.Task))

    val half = (1L..6L).map { PastFinish(ItemKind.Deadline, today.minusDays(it * 2), today.minusDays(it * 2 - it % 2)) }
    assertEquals(0, learn(finishes = half).leadDays(ItemKind.Deadline))
  }

  @Test
  fun a_time_of_day_is_hard_only_when_reminders_there_are_almost_always_passed_on() {
    val mornings = (1L..5L).map { PastAnswer(today.minusDays(it).atTime(10, 0), ReminderAnswer.NotNow) }
    val evenings = (1L..4L).map { PastAnswer(today.minusDays(it).atTime(19, 0), ReminderAnswer.NotNow) } + PastAnswer(today.minusDays(6).atTime(20, 0), ReminderAnswer.Started)
    val afternoons = (1L..3L).map { PastAnswer(today.minusDays(it).atTime(13, 0), ReminderAnswer.NotNow) }
    val habits = learn(answers = mornings + evenings + afternoons)
    assertTrue(habits.isHardTime(now))
    assertTrue(habits.isHardTime(today.atTime(18, 0)))
    assertFalse(habits.isHardTime(today.atTime(13, 0)))

    val threeOfFive = (1L..5L).map { PastAnswer(today.minusDays(it).atTime(10, 0), if (it <= 3) ReminderAnswer.NotNow else ReminderAnswer.Started) }
    assertFalse(learn(answers = threeOfFive).isHardTime(now))
  }

  @Test
  fun the_reason_says_how_long_it_usually_takes() {
    val habits = SuggestionHabits(learnedTaskMinutes = 30, learnedStepMinutes = 25)
    val task = Made.item("Email advisor", inDays = 1)
    val paper = Made.withSteps(Made.item("Paper", ItemKind.Deadline, 3), 2)
    assertEquals("Due tomorrow, usually takes you about 30 min", NextAction.pick(listOf(task), emptyList(), now, emptySet(), habits)!!.reason)
    assertTrue(NextAction.pick(paper, emptyList(), now, emptySet(), habits)!!.reason.contains("2 steps left, steps usually take you about 25 min"))
  }

  @Test
  fun a_smaller_day_or_running_late_makes_a_big_item_more_pressing() {
    val big = Made.withSteps(Made.item("Lab report", ItemKind.Deadline, 2), 9)
    val soon = Made.item("Reading quiz", inDays = 1)
    assertEquals("Reading quiz", NextAction.pick(listOf(soon) + big, emptyList(), now, emptySet())!!.item.title)
    assertEquals("Lab report", NextAction.pick(listOf(soon) + big, emptyList(), now, emptySet(), SuggestionHabits(learnedDayMinutes = 60))!!.item.title)
    assertEquals("Lab report", NextAction.pick(big + soon, emptyList(), now, emptySet(), SuggestionHabits(runsLate = listOf(ItemKind.Deadline)))!!.item.title)
  }

  @Test
  fun at_a_hard_time_a_short_item_goes_first_unless_something_is_pressing() {
    val hard = SuggestionHabits(hardBlocks = listOf(now.hour / SuggestionHabits.BLOCK_HOURS))
    val paper = Made.item("Paper", ItemKind.Deadline, 3)
    val task = Made.item("Email advisor", inDays = 5)
    assertEquals("Paper", NextAction.pick(listOf(paper, task), emptyList(), now, emptySet())!!.item.title)
    val pick = NextAction.pick(listOf(paper, task), emptyList(), now, emptySet(), hard)!!
    assertEquals("Email advisor", pick.item.title)
    assertTrue(pick.reason.endsWith("a short one for this time of day"))
    val pressing = NextAction.pick(listOf(paper, task, Made.item("Lab report", ItemKind.Deadline, 0)), emptyList(), now, emptySet(), hard)!!
    assertEquals("Lab report", pressing.item.title)
    assertFalse(pressing.reason.contains("short one"))
  }
}
