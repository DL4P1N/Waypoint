package io.github.dl4p1n.waypoint.core.evening

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC's BedtimeTests, on the phone's schedule. 2026-11-02 is a Monday; a made-up Tuesday 9:30 class, 15 minutes away. */
class BedtimeTest {
  private val tuesday = LocalDate.of(2026, 11, 3)
  private val noClass = LocalDate.of(2026, 11, 10)

  private fun classOn(start: LocalTime, title: String = "CS 101", travel: Int = 15): (LocalDate) -> MorningCommitment? = { day ->
    if (day.dayOfWeek == DayOfWeek.TUESDAY && day != noClass) MorningCommitment(day.atTime(start), title, travel) else null
  }

  private val bedtimes = BedtimeSchedule(BedtimeSettings(), classOn(LocalTime.of(9, 30)))

  // Just the two routine reminders, with the wind-down stages turned off.
  private val routineOnly =
    BedtimeSchedule(BedtimeSettings(headsUpMinutes = null, saveSpotMinutes = null, routineMinutes = null, wrapUpMinutes = null, bedMinutes = null), classOn(LocalTime.of(9, 30)))

  private fun monday(hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 11, 2, hour, minute)

  @Test
  fun works_back_from_leave_time_through_getting_ready_and_sleep() {
    val plan = bedtimes.plan(monday(20))
    // 9:15 leave, 8:30 up, 8 hours of sleep.
    assertEquals(LocalDateTime.of(2026, 11, 3, 0, 30), plan.bedtime)
    assertEquals(LocalDateTime.of(2026, 11, 3, 8, 30), plan.nightEnds)
    assertEquals("CS 101", plan.commitment)
    assertTrue(plan.isSchoolNight)
  }

  @Test
  fun a_late_class_is_capped_at_the_latest_bedtime() {
    val plan = BedtimeSchedule(BedtimeSettings(), classOn(LocalTime.of(15, 0), "Late")).plan(monday(20))
    assertEquals(LocalDateTime.of(2026, 11, 3, 1, 0), plan.bedtime)
    assertFalse(plan.isSchoolNight)
  }

  @Test
  fun a_morning_without_class_uses_the_latest_bedtime() {
    val plan = bedtimes.plan(LocalDateTime.of(2026, 11, 3, 20, 0))
    assertNull(plan.first)
    assertEquals(LocalDateTime.of(2026, 11, 4, 1, 0), plan.bedtime)
  }

  @Test
  fun a_no_class_date_uses_the_latest_bedtime() {
    assertNull(bedtimes.plan(LocalDateTime.of(2026, 11, 9, 20, 0)).first)
  }

  @Test
  fun an_evening_latest_bedtime_means_the_night_before() {
    val schedule = BedtimeSchedule(BedtimeSettings(latestBedtime = LocalTime.of(23, 0)), classOn(LocalTime.of(9, 30)))
    assertEquals(LocalDateTime.of(2026, 11, 2, 23, 0), schedule.plan(monday(20)).bedtime)
  }

  @Test
  fun after_midnight_is_still_the_same_night() {
    assertEquals(LocalDateTime.of(2026, 11, 3, 0, 30), bedtimes.plan(LocalDateTime.of(2026, 11, 3, 2, 0)).bedtime)
  }

  @Test
  fun reminds_once_each_before_a_morning_class() {
    val reminders = BedtimeReminders(routineOnly)
    val bedtime = LocalDateTime.of(2026, 11, 3, 0, 30)
    assertNull(reminders.check(bedtime.minusMinutes(76)))
    assertEquals(BedtimeTask.EveningStep, reminders.check(bedtime.minusMinutes(75))!!.task)
    assertNull(reminders.check(bedtime.minusMinutes(74)))
    assertEquals(BedtimeTask.WindDownStep, reminders.check(bedtime.minusMinutes(30))!!.task)
    assertNull(reminders.check(bedtime.minusMinutes(29)))
  }

  @Test
  fun starting_late_sends_one_reminder_covering_what_was_missed() {
    val reminders = BedtimeReminders(routineOnly)
    val late = LocalDateTime.of(2026, 11, 3, 0, 10)
    val reminder = reminders.check(late)!!
    assertEquals(BedtimeTask.WindDownStep, reminder.task)
    assertEquals(listOf(BedtimeTask.EveningStep), reminder.also)
    assertNull(reminders.check(late))
  }

  @Test
  fun nothing_is_sent_past_bedtime() {
    assertNull(BedtimeReminders(bedtimes).check(LocalDateTime.of(2026, 11, 3, 2, 0)))
  }

  @Test
  fun nothing_is_sent_before_a_morning_without_class() {
    assertNull(BedtimeReminders(bedtimes).check(LocalDateTime.of(2026, 11, 4, 0, 30)))
  }

  @Test
  fun an_afternoon_class_is_not_a_school_morning() {
    val reminders = BedtimeReminders(BedtimeSchedule(BedtimeSettings(), classOn(LocalTime.of(13, 0), "Late")))
    assertNull(reminders.check(LocalDateTime.of(2026, 11, 3, 0, 30)))
  }

  @Test
  fun a_morning_shift_sets_the_night_for_work() {
    val shift = { day: LocalDate -> if (day == tuesday) WorkShift(day, LocalTime.of(8, 0), LocalTime.of(16, 0), 0) else null }
    val plan = BedtimeSchedule(BedtimeSettings(), firstShift = shift).plan(monday(20))
    // Working from home: 8:00 start, no commute, 45 minutes to get ready, 8 hours of sleep.
    assertEquals(LocalDateTime.of(2026, 11, 2, 23, 15), plan.bedtime)
    assertEquals("work", plan.commitment)
    assertTrue(plan.isSchoolNight)
  }

  @Test
  fun a_class_that_needs_leaving_first_wins_over_a_later_shift() {
    val shift = { day: LocalDate -> if (day == tuesday) WorkShift(day, LocalTime.of(11, 0), LocalTime.of(15, 0), 0) else null }
    val plan = BedtimeSchedule(BedtimeSettings(), classOn(LocalTime.of(9, 30)), shift).plan(monday(20))
    assertEquals("CS 101", plan.commitment)
    assertNull(plan.shift)
  }

  @Test
  fun an_afternoon_shift_is_not_an_early_morning() {
    val shift = { day: LocalDate -> if (day == tuesday) WorkShift(day, LocalTime.of(13, 0), LocalTime.of(17, 0)) else null }
    assertFalse(BedtimeSchedule(BedtimeSettings(), firstShift = shift).plan(monday(20)).isSchoolNight)
  }

  @Test
  fun the_wind_down_covers_the_first_stage_to_an_hour_after_bedtime() {
    // Heads-up at 90 minutes before 12:30 AM.
    assertNull(bedtimes.windDown(monday(22, 59)))
    assertNotNull(bedtimes.windDown(monday(23, 0)))
    assertNotNull(bedtimes.windDown(LocalDateTime.of(2026, 11, 3, 1, 29)))
    assertNull(bedtimes.windDown(LocalDateTime.of(2026, 11, 3, 1, 30)))
  }

  @Test
  fun quiet_runs_from_the_wrap_up_until_morning_only_when_turned_on() {
    assertFalse(bedtimes.isQuiet(LocalDateTime.of(2026, 11, 3, 0, 20)))
    val quiet = BedtimeSchedule(BedtimeSettings(quietAfterWrapUp = true), classOn(LocalTime.of(9, 30)))
    assertFalse(quiet.isQuiet(LocalDateTime.of(2026, 11, 3, 0, 14)))
    assertTrue(quiet.isQuiet(LocalDateTime.of(2026, 11, 3, 0, 15)))
    assertTrue(quiet.isQuiet(LocalDateTime.of(2026, 11, 3, 8, 29)))
    assertFalse(quiet.isQuiet(LocalDateTime.of(2026, 11, 3, 8, 30)))
  }

  @Test
  fun a_snooze_comes_back_once_as_the_bedtime_stage() {
    val log = MemoryBedtimeLog()
    val reminders = BedtimeReminders(bedtimes, log)
    log.snoozedUntil = LocalDateTime.of(2026, 11, 3, 0, 45)
    assertEquals(LocalDateTime.of(2026, 11, 3, 0, 45), reminders.nextAt(LocalDateTime.of(2026, 11, 3, 0, 31)))
    assertEquals(BedtimeTask.Bed, reminders.check(LocalDateTime.of(2026, 11, 3, 0, 46))!!.task)
    assertNull(log.snoozedUntil)
  }

  @Test
  fun the_alarm_looks_again_at_the_next_unsent_stage() {
    val log = MemoryBedtimeLog()
    val reminders = BedtimeReminders(bedtimes, log)
    assertEquals(LocalDateTime.of(2026, 11, 2, 23, 0), reminders.nextAt(monday(12)))
    reminders.check(monday(23, 0))
    assertEquals(LocalDateTime.of(2026, 11, 2, 23, 15), reminders.nextAt(monday(23, 0)))
    // Skipped for the night: nothing more in the next two nights, which have no early class.
    for (task in BedtimeTask.entries) log.markSent(tuesday, task)
    assertNull(reminders.nextAt(monday(23, 1)))
  }

  @Test
  fun the_step_names_come_from_settings_and_blank_falls_back() {
    val settings = BedtimeSettings(eveningStepName = "  Made up stretch ", windDownStepName = " ")
    assertEquals("Made up stretch", settings.eveningStepLabel())
    assertEquals(BedtimeSettings.DEFAULT_WIND_DOWN_STEP_NAME, settings.windDownStepLabel())
  }
}
