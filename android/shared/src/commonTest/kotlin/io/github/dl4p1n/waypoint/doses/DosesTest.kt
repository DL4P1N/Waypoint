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
    assertEquals("Already marked taken at 8:12 AM.", Doses.alreadyTaken(DoseTaken(today, at(8, 12)), now))
    assertEquals("Already marked taken yesterday at 8:12 AM.", Doses.alreadyTaken(DoseTaken(today.minusDays(1), at(8, 12, today.minusDays(1))), now))
    // A mark kept for another day than it was pressed on names its dose.
    assertEquals("Already marked taken yesterday at 11:50 PM, for today's dose.", Doses.alreadyTaken(DoseTaken(today, at(23, 50, today.minusDays(1))), now))
    assertEquals("Made up vitamin: marked taken at 3:00 PM, for tomorrow's dose.", Doses.marked("Made up vitamin", now, today.plusDays(1)))
    assertEquals("Made up vitamin: marked taken at 3:00 PM, for yesterday's dose.", Doses.marked("Made up vitamin", now, today.minusDays(1)))
    assertEquals("Made up vitamin: marked taken at 3:00 PM.", Doses.marked("Made up vitamin", now, today))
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

  @Test
  fun took_it_late_in_the_evening_is_about_the_dose_due_just_after_midnight() {
    val night = dose.copy(dueDate = "2026-12-10", dueTime = "00:30")
    // Today's was taken, so the dose is on tomorrow: from less than six hours before, a Took it is tomorrow's.
    assertEquals(today.plusDays(1), Doses.earlyDay(night, at(23, 50)))
    assertEquals(today.plusDays(1), Doses.earlyDay(night, at(18, 31)))
    assertNull(Doses.earlyDay(night, at(18, 30)))
    // Still on today, unanswered: tomorrow's is the next one all the same.
    assertEquals(today.plusDays(1), Doses.earlyDay(night.copy(dueDate = "2026-12-09"), at(23, 50)))
    // Every other day, with the next one two days off: not early.
    assertNull(Doses.earlyDay(night.copy(dueDate = "2026-12-11", recurrence = "Day/2/"), at(23, 50)))
    assertNull(Doses.earlyDay(night.copy(dueDate = "2026-12-09", recurrence = "Day/2/"), at(23, 50)))
    // A morning dose, or one with no time of day: never.
    assertNull(Doses.earlyDay(dose.copy(dueDate = "2026-12-10"), at(23, 50)))
    assertNull(Doses.earlyDay(night.copy(dueTime = null), at(23, 50)))
  }
}
