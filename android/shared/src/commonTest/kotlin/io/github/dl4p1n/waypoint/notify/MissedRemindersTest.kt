package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

/** Reminders that came due while notifications were off, with made-up times. */
class MissedRemindersTest {
  private fun at(hour: Int, minute: Int = 0, day: Int = 8) = LocalDateTime(2026, 12, day, hour, minute)

  private data class Missed(val title: String, val at: LocalDateTime, val dose: Boolean = false)

  private fun split(now: LocalDateTime, vararg missed: Missed) =
    MissedReminders.split(missed.toList(), now, { it.at }, { it.dose }).let { split -> split.cards.map { it.title } to split.note.map { it.title } }

  @Test
  fun recent_ones_get_a_card_and_old_ones_go_in_the_note() {
    val result = split(at(17), Missed("last week", at(9, day = 1)), Missed("this morning", at(9)), Missed("an hour ago", at(16)), Missed("just now", at(17)))
    assertEquals(listOf("an hour ago", "just now") to listOf("last week", "this morning"), result)
  }

  @Test
  fun there_are_never_more_than_three_cards() {
    val result = split(at(17), Missed("a", at(16, 10)), Missed("b", at(16, 20)), Missed("c", at(16, 30)), Missed("d", at(16, 40)), Missed("e", at(16, 50)))
    assertEquals(listOf("c", "d", "e") to listOf("a", "b"), result)
  }

  @Test
  fun todays_dose_gets_a_card_first_however_long_ago_it_came() {
    val result = split(at(17), Missed("pill", at(8), dose = true), Missed("a", at(16, 10)), Missed("b", at(16, 20)), Missed("c", at(16, 30)))
    assertEquals(listOf("pill", "b", "c") to listOf("a"), result)
  }

  @Test
  fun the_note_says_how_many_and_names_the_first_few() {
    assertEquals("1 reminder came while notifications were off", MissedReminders.title(1))
    assertEquals("5 reminders came while notifications were off", MissedReminders.title(5))
    assertEquals("Made-up call. See To do.", MissedReminders.body(listOf("Made-up call")))
    assertEquals("a, b, c and 2 more. See To do.", MissedReminders.body(listOf("a", "b", "c", "d", "e")))
  }

  @Test
  fun being_off_is_remembered_from_when_it_was_first_seen_until_theyre_back() {
    val off = NotificationsOff(MemoryKeyValues())
    assertNull(off.look(on = true, at(9)))
    assertFalse(off.held(at(8)))

    assertNull(off.look(on = false, at(10)))
    assertNull(off.look(on = false, at(12)))
    assertEquals(at(10), off.since)

    assertEquals(at(10), off.look(on = true, at(15)))
    assertNull(off.since)
    assertTrue(off.held(at(12)))
    assertFalse(off.held(at(15, 30)))
    // Only the first look after they're back says so.
    assertNull(off.look(on = true, at(16)))
    assertFalse(off.held(at(15, 30)))
  }
}
