package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The energy buttons and Not now's memory, as the PC's EnergyPicks and NotNowDeclines work. */
class EnergyPicksTest {
  private val now = Made.now
  private val today = Made.today

  @Test
  fun fifteen_minutes_picks_the_most_pressing_small_thing() {
    val paper = Made.item("Paper #2", ItemKind.Deadline, 2)
    val email = Made.item("Email the made-up club", inDays = 1)
    val later = Made.item("Water plants", inDays = 6)
    val pick = EnergyPicks.pick(listOf(paper, later, email), EnergyLevel.FifteenMinutes, today)!!
    assertEquals("Email the made-up club", pick.item.title)
    assertEquals("It's a small one. It's due tomorrow.", pick.reason)
    assertEquals("For 15 minutes: Email the made-up club. It's a small one. It's due tomorrow.", EnergyPicks.reply(EnergyLevel.FifteenMinutes, pick))
  }

  @Test
  fun a_step_is_small_and_names_its_task() {
    val essay = Made.withSteps(Made.item("Essay", ItemKind.Deadline, 0), 2)
    val pick = EnergyPicks.pick(essay, EnergyLevel.FifteenMinutes, today)!!
    assertEquals("Essay step 1", pick.item.title)
    assertEquals("The next small step on Essay. It's due today.", pick.reason)
  }

  @Test
  fun low_energy_picks_a_task_before_a_step() {
    val essay = Made.withSteps(Made.item("Essay", ItemKind.Deadline, 0), 2)
    val plants = Made.item("Water plants", inDays = 5)
    assertEquals("Water plants", EnergyPicks.pick(essay + plants, EnergyLevel.LowEnergy, today)!!.item.title)
    assertEquals("For low energy", EnergyPicks.heading(EnergyLevel.LowEnergy))
  }

  @Test
  fun a_big_item_is_only_opened_when_nothing_small_is_waiting() {
    val paper = Made.item("Paper", ItemKind.Deadline, 3)
    val far = Made.item("Final paper", ItemKind.Deadline, 30)
    val pick = EnergyPicks.pick(listOf(paper, far), EnergyLevel.LowEnergy, today)!!
    assertEquals("Paper", pick.item.title)
    assertEquals("Nothing small is waiting, so just open it. It's due Thursday.", pick.reason)
    assertNull(EnergyPicks.pick(listOf(far), EnergyLevel.LowEnergy, today))
  }

  @Test
  fun repeating_reminders_and_done_items_are_never_picked() {
    val open =
      listOf(
        Made.item("Weekly chore", recurs = Recurrence(RecurrenceUnit.Week)),
        Made.item("Call home", ItemKind.Reminder),
        Made.item("Done one").copy(done = true),
      )
    assertNull(EnergyPicks.pick(open, EnergyLevel.FifteenMinutes, today))
  }

  @Test
  fun a_decline_lasts_one_snooze_window() {
    var stored = NotNowDeclines.add(null, "item:1", now)
    stored = NotNowDeclines.add(stored, "item:2", now.plusMinutes(5))
    assertEquals(setOf("item:1", "item:2"), NotNowDeclines.read(stored, now.plusMinutes(14)))
    assertEquals(setOf("item:2"), NotNowDeclines.read(stored, now.plusMinutes(15)))
    assertTrue(NotNowDeclines.read(stored, now.plusMinutes(25)).isEmpty())
    assertTrue(NotNowDeclines.read("not a list", now).isEmpty())
    assertEquals("2026-11-09T10:20:00|item:2", NotNowDeclines.add(stored, "item:2", now.plusMinutes(5)).lines().last())
  }

  @Test
  fun a_declined_item_is_passed_over_by_the_buttons_and_the_suggestion() {
    val first = Made.item("Email the made-up club")
    val plants = Made.item("Water plants", inDays = 1)
    val open = listOf(first, plants)
    val declined = NotNowDeclines.read(NotNowDeclines.add(null, ItemRefs.of(first), now), now.plusMinutes(1))
    assertEquals(first.id, EnergyPicks.pick(open, EnergyLevel.LowEnergy, today)!!.item.id)
    assertEquals("Water plants", EnergyPicks.pick(open, EnergyLevel.LowEnergy, today, declined)!!.item.title)
    assertEquals("Water plants", EnergyPicks.pick(open, EnergyLevel.FifteenMinutes, today, declined)!!.item.title)
    assertEquals("Water plants", NextAction.pick(open, emptyList(), now.plusMinutes(1), emptySet(), declined = declined)!!.item.title)
  }

  @Test
  fun a_declined_step_passes_over_its_task() {
    val paper = Made.withSteps(Made.item("Paper", ItemKind.Deadline, 1), 2)
    val plants = Made.item("Water plants", inDays = 3)
    val open = paper + plants
    val declined = setOf(ItemRefs.of(paper[1]))
    assertTrue(ItemRefs.of(paper[0]) in NotNowDeclines.withParents(declined, open))
    assertEquals(plants.id, EnergyPicks.pick(open, EnergyLevel.LowEnergy, today, declined)!!.item.id)
    assertEquals(plants.id, NextAction.pick(open, emptyList(), now, emptySet(), declined = declined)!!.item.id)
    assertEquals(7L, ItemRefs.idOf("item:7"))
    assertNull(ItemRefs.idOf("feed:7"))
  }
}
