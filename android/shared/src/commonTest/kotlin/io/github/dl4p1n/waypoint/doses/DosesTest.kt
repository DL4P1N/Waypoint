package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.plan.RepeatRules
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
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

  @Test
  fun a_follow_up_with_no_day_of_its_own_goes_by_how_near_the_dose_is() {
    fun day(time: LocalTime, back: LocalDateTime, followUp: Boolean = true) = Doses.cardDay(today, time, followUp, back)
    // Not now on a reminder set an hour ahead of a 10 AM dose comes back at 9:10 for today's. A sync leaves it with no
    // day of its own, and it used to read as yesterday's.
    assertEquals(today, day(LocalTime(10, 0), at(9, 10)))
    assertEquals(today, day(LocalTime(10, 0), at(4, 1)))
    // Six hours before or more, the dose has moved on since Not now was pressed: the night before.
    assertEquals(today.minusDays(1), day(LocalTime(10, 0), at(4, 0)))
    assertEquals(today.minusDays(1), day(LocalTime(23, 50), at(0, 3)))
    assertEquals(today.minusDays(1), day(LocalTime(22, 0), at(0, 40)))
    // After the dose's time, and anything that isn't a follow-up: the dose's own day.
    assertEquals(today, day(LocalTime(22, 0), at(22, 10)))
    assertEquals(today, day(LocalTime(10, 0), at(4, 0), followUp = false))
    // The evening before, after that day's time: Not now pressed where yesterday wasn't over, for yesterday's.
    assertEquals(today.minusDays(1), day(LocalTime(22, 0), LocalDateTime(today.minusDays(1), LocalTime(22, 10))))
    assertEquals(today.minusDays(1), day(LocalTime(22, 0), LocalDateTime(today.minusDays(1), LocalTime(22, 0))))
    // Before that day's time it was for the one before it.
    assertEquals(today.minusDays(2), day(LocalTime(22, 0), LocalDateTime(today.minusDays(1), LocalTime(21, 59))))

    // Not now on a card whose dose has moved on comes back while its day isn't over, or its time was under six hours ago.
    assertTrue(Doses.comesBack(today, LocalTime(22, 0), at(9, 0)))
    assertTrue(Doses.comesBack(today.plusDays(1), LocalTime(22, 0), at(23, 0)))
    assertTrue(Doses.comesBack(today.minusDays(1), LocalTime(22, 0), at(0, 5)))
    assertTrue(Doses.comesBack(today.minusDays(1), LocalTime(22, 0), at(3, 59)))
    assertFalse(Doses.comesBack(today.minusDays(1), LocalTime(22, 0), at(4, 0)))
    assertFalse(Doses.comesBack(today.minusDays(1), LocalTime(8, 0), at(0, 5)))
    assertFalse(Doses.comesBack(today.minusDays(1), null, at(0, 5)))
    assertTrue(Doses.comesBack(today, null, at(23, 0)))

    // The day this phone kept with the row comes first, whatever the clock says.
    val early = dose.copy(dueTime = "05:00")
    val back = ReminderEntity(itemId = 1, remindAt = "2026-12-09T00:05:00", followUp = true)
    assertEquals(today, Doses.cardDay(early, back))
    assertEquals(today.minusDays(1), Doses.cardDay(early, back.copy(dueOn = "2026-12-08")))
  }
}
