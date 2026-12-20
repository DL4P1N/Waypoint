package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.plan.RepeatRules
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** Doses, the PC's rules and words. All the data is made up. */
class DosesTest {
  private val today = LocalDate(2026, 12, 9)
  private val now = at(15, 0)
  private val dose = ItemEntity(id = 1, kind = "Reminder", title = "Made up vitamin", dueDate = "2026-12-09", dueTime = "08:00", recurrence = "Day/1/", dose = true)

  private fun at(hour: Int, minute: Int, day: LocalDate = today) = LocalDateTime(day, LocalTime(hour, minute))

  @Test
  fun answers_say_only_what_was_marked() {
    val record = DoseRecord(dose, listOf(DoseTaken(today, at(8, 12))))
    assertEquals("Yes, at 8:12 AM today.", Doses.answer(record, false, now))
    assertEquals("Not marked today. Nothing marked in the last 30 days.", Doses.answer(DoseRecord(dose, emptyList()), false, now))
    assertEquals("Already marked taken at 8:12 AM.", Doses.alreadyTaken(at(8, 12), now))
    assertEquals("Already marked taken yesterday at 8:12 AM.", Doses.alreadyTaken(at(8, 12, today.minusDays(1)), now))
    assertEquals("Made up vitamin: marked taken at 3:00 PM.", Doses.marked("Made up vitamin", now))
    assertEquals("on Monday", Doses.whenOf(at(8, 0, today.minusDays(2)), now))
    assertEquals("on Nov 9", Doses.whenOf(at(8, 0, LocalDate(2026, 11, 9)), now))
  }

  @Test
  fun only_a_repeating_top_item_can_be_a_dose() {
    assertTrue(Doses.canMark(dose.copy(dose = false)))
    assertFalse(Doses.canMark(dose.copy(recurrence = null)))
    assertFalse(Doses.canMark(dose.copy(parentItemId = 4)))
    assertFalse(Doses.canMark(dose.copy(done = true)))
    assertTrue(Doses.isDose(dose))
    assertFalse(Doses.isDose(dose.copy(recurrence = null)))
    assertEquals("Made up vitamin is now a dose. Its reminder says Took it.", Doses.nowADose("Made up vitamin"))
    assertEquals("Made up vitamin is a plain reminder again.", Doses.plainAgain("Made up vitamin"))
  }

  @Test
  fun a_dose_whose_day_ended_moves_on_to_today_even_after_todays_time() {
    fun next(keepToday: Boolean) = RepeatRules.nextDate(Recurrence(RecurrenceUnit.Day), today.minusDays(1), null, LocalTime(8, 0), at(9, 30), keepToday)
    assertEquals(today, next(keepToday = true))
    assertEquals(today.plusDays(1), next(keepToday = false))
  }

  @Test
  fun took_it_just_after_midnight_is_about_last_nights_dose() {
    val tonight = dose.copy(dueTime = "22:00")
    // Midnight moved last night's untaken one on to tonight's; at 12:40 AM it's last night's being taken.
    assertEquals(today.minusDays(1), Doses.lateDay(tonight, at(0, 40)))
    assertEquals(today.minusDays(1), Doses.lateDay(tonight, at(3, 59)))
    // Too long after last night's time, or today's time has come: it's today's.
    assertNull(Doses.lateDay(tonight, at(4, 0)))
    assertNull(Doses.lateDay(tonight, at(22, 30)))
    // A morning dose at 12:40 AM: yesterday's went past long ago.
    assertNull(Doses.lateDay(dose, at(0, 40)))
    // Not on today, or with no time to go by.
    assertNull(Doses.lateDay(tonight.copy(dueDate = "2026-12-10"), at(0, 40)))
    assertNull(Doses.lateDay(tonight.copy(dueTime = null), at(0, 40)))
  }
}
