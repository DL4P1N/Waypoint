package io.github.dl4p1n.waypoint.evening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * The evening's notifications laid out ahead for the iPhone, from the same rules as EveningPlan. A made-up 8 AM shift
 * from home on Tuesdays, so bed is 11:15 PM Monday. Dec 7 2026 is a Monday. Gentle only: nothing here locks anything.
 */
class EveningNotificationsTest {
  private class Log(override var briefingOn: Boolean = false, override var weekOn: Boolean = false) : SummaryLog {
    override var lastBriefing: LocalDate? = null
    override var lastWeek: LocalDate? = null
  }

  private val shift = { day: LocalDate -> if (day.dayOfWeek == DayOfWeek.TUESDAY) WorkShift(day, LocalTime(8, 0), LocalTime(16, 0), 0) else null }
  private val schedule = BedtimeSchedule(BedtimeSettings(), firstShift = shift)
  private val tuesday = LocalDate(2026, 12, 8)

  private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime(2026, 12, day, hour, minute)

  @Test
  fun each_stage_of_the_night_is_planned_once_at_its_time_with_its_words() {
    val list = EveningNotifications.plan(at(7, 12), schedule, MemoryBedtimeLog(), Log(), nights = 1)
    assertEquals(
      listOf(
        at(7, 21, 45) to BedtimeTask.HeadsUp,
        at(7, 22, 0) to BedtimeTask.EveningStep,
        at(7, 22, 15) to BedtimeTask.SaveSpot,
        at(7, 22, 30) to BedtimeTask.Routine,
        at(7, 22, 45) to BedtimeTask.WindDownStep,
        at(7, 23, 0) to BedtimeTask.WrapUp,
        at(7, 23, 15) to BedtimeTask.Bed,
      ),
      list.map { it.at to it.task },
    )
    assertTrue(list.all { it.kind == NotificationKind.Stage && it.morning == tuesday })
    assertEquals("bedtime:2026-12-08:HeadsUp", list[0].id)
    assertEquals("Choose one last thing to finish", list[0].title)
    assertEquals("Bed by 11:15 PM for work.", list[0].body)
    assertEquals("Evening step", list[1].step)
    assertEquals("Time for evening step", list[1].title)
    assertTrue(list[2].saveSpot)
    assertEquals("Let's write down where you stopped", list[2].title)
    assertTrue(list[5].saveSpot)
    assertEquals("Bedtime", list[6].title)
    assertEquals("Time to head to bed for work. Snooze if you need a little longer.", list[6].body)
    assertTrue(list[6].snoozes)
    assertFalse(list[0].snoozes)
  }

  @Test
  fun only_nights_before_a_morning_shift_get_stages_and_the_summaries_come_each_day() {
    val list = EveningNotifications.plan(at(7, 12), schedule, MemoryBedtimeLog(), Log(briefingOn = true, weekOn = true), nights = 7, briefing = { "Made up briefing for $it" }, week = { "Made up week of $it" })
    // Only Tuesday's morning has a shift in the week ahead.
    assertEquals(setOf(tuesday), list.filter { it.kind == NotificationKind.Stage }.map { it.morning }.toSet())
    // Today's briefing time has passed; the next six mornings each get one.
    val briefings = list.filter { it.kind == NotificationKind.Briefing }
    assertEquals((8..13).map { at(it, 7, 30) }, briefings.map { it.at })
    assertEquals("Today", briefings[0].title)
    assertEquals("Made up briefing for 2026-12-08", briefings[0].body)
    assertEquals("briefing:2026-12-08", briefings[0].id)
    val week = list.single { it.kind == NotificationKind.Week }
    assertEquals(at(13, 18, 0), week.at)
    assertEquals("Your week", week.title)
    assertEquals("Made up week of 2026-12-13", week.body)
    assertEquals("week:2026-12-13", week.id)
    assertEquals(list.sortedBy { it.at }, list)
  }

  @Test
  fun what_went_out_or_is_past_is_left_off_and_a_saved_spot_quiets_its_stage() {
    val log = MemoryBedtimeLog()
    log.markSent(tuesday, BedtimeTask.Routine)
    val list = EveningNotifications.plan(at(7, 22, 0), schedule, log, Log(), nights = 1, lastSpotSaved = at(7, 21, 50), working = "Made up essay")
    // 9:45 and 10:00 are past (10:00 is now), the routine stage went out, and the spot was saved in tonight's wind-down.
    assertEquals(listOf(BedtimeTask.WindDownStep, BedtimeTask.WrapUp, BedtimeTask.Bed), list.map { it.task })
    val wrapUp = list.single { it.task == BedtimeTask.WrapUp }
    assertEquals("Last call before bed", wrapUp.title)
    assertEquals("Your spot is saved, so you can stop here. Bed by 11:15 PM for work.", wrapUp.body)
    assertFalse(wrapUp.saveSpot)
  }

  @Test
  fun the_task_in_progress_is_named_in_tonights_save_spot_stage_only() {
    val twoTuesdays = { day: LocalDate -> if (day.dayOfWeek == DayOfWeek.TUESDAY) WorkShift(day, LocalTime(8, 0), LocalTime(16, 0), 0) else null }
    val list = EveningNotifications.plan(at(7, 12), BedtimeSchedule(BedtimeSettings(), firstShift = twoTuesdays), MemoryBedtimeLog(), Log(), nights = 8, working = "Made up essay")
    val spots = list.filter { it.task == BedtimeTask.SaveSpot }
    assertEquals(listOf(tuesday, LocalDate(2026, 12, 15)), spots.map { it.morning })
    assertEquals("Use Save my spot to write where you are on Made up essay and what's next.\nBed by 11:15 PM for work.", spots[0].body)
    assertEquals("Use Save my spot to write where you are and what's next.\nBed by 11:15 PM for work.", spots[1].body)
  }

  @Test
  fun a_skipped_night_has_nothing_planned() {
    val log = MemoryBedtimeLog()
    val local = log
    for (task in BedtimeTask.entries) local.markSent(tuesday, task)
    assertEquals(emptyList(), EveningNotifications.plan(at(7, 12), schedule, log, Log(), nights = 7))
  }

  @Test
  fun a_snooze_comes_back_as_the_bedtime_stage() {
    val log = MemoryBedtimeLog()
    log.markSent(tuesday, BedtimeTask.Bed)
    log.snoozedUntil = at(7, 23, 30)
    val list = EveningNotifications.plan(at(7, 23, 16), schedule, log, Log(), nights = 1)
    val snooze = list.single()
    assertEquals(EveningNotifications.SNOOZE_ID, snooze.id)
    assertEquals(NotificationKind.Snooze, snooze.kind)
    assertEquals(at(7, 23, 30), snooze.at)
    assertEquals("Bedtime", snooze.title)
    assertTrue(snooze.snoozes)
    assertEquals(tuesday, snooze.morning)
  }

  @Test
  fun a_quiet_night_holds_the_briefing_until_it_ends_while_still_in_its_hours() {
    // A 9 AM shift from home and 9.5 hours of sleep: bed at 10:45 PM Monday, the night ends 8:15 AM Tuesday.
    val late = { day: LocalDate -> if (day.dayOfWeek == DayOfWeek.TUESDAY) WorkShift(day, LocalTime(9, 0), LocalTime(16, 0), 0) else null }
    val quiet = BedtimeSchedule(BedtimeSettings(quietAfterWrapUp = true, sleepHours = 9.5), firstShift = late)
    val briefings = EveningNotifications.plan(at(7, 12), quiet, MemoryBedtimeLog(), Log(briefingOn = true), nights = 2).filter { it.kind == NotificationKind.Briefing }
    assertEquals(listOf(at(8, 8, 15)), briefings.map { it.at })
  }

  @Test
  fun the_summaries_already_sent_and_switched_off_are_left_off() {
    val log = Log(briefingOn = true, weekOn = false).apply { lastBriefing = tuesday }
    val briefings = EveningNotifications.plan(at(7, 12), schedule, MemoryBedtimeLog(), log, nights = 3).filter { it.kind != NotificationKind.Stage }
    assertEquals(listOf("briefing:2026-12-09"), briefings.map { it.id })
  }

  @Test
  fun the_list_keeps_to_the_limit_soonest_first() {
    val list = EveningNotifications.plan(at(7, 12), schedule, MemoryBedtimeLog(), Log(briefingOn = true), nights = 7, limit = 3)
    assertEquals(listOf(at(7, 21, 45), at(7, 22, 0), at(7, 22, 15)), list.map { it.at })
  }

  @Test
  fun a_delivered_notification_is_marked_so_it_is_not_sent_again() {
    val log = MemoryBedtimeLog()
    val summaries = Log(briefingOn = true)
    assertTrue(EveningNotifications.delivered(EveningNotifications.stageId(tuesday, BedtimeTask.HeadsUp), log, summaries))
    assertTrue(log.wasSent(tuesday, BedtimeTask.HeadsUp))
    assertTrue(EveningNotifications.delivered(EveningNotifications.briefingId(tuesday), log, summaries))
    assertEquals(tuesday, summaries.lastBriefing)
    assertTrue(EveningNotifications.delivered(EveningNotifications.weekId(LocalDate(2026, 12, 13)), log, summaries))
    assertEquals(LocalDate(2026, 12, 13), summaries.lastWeek)
    log.snoozedUntil = at(7, 23, 30)
    assertTrue(EveningNotifications.delivered(EveningNotifications.SNOOZE_ID, log, summaries))
    assertNull(log.snoozedUntil)
    assertFalse(EveningNotifications.delivered("bedtime:not-a-date:Bed", log, summaries))
    assertFalse(EveningNotifications.delivered("something else", log, summaries))

    // And the plan made after leaves them off, while the check at that moment has nothing more to send for them.
    val plan = EveningPlan(schedule, log, summaries)
    assertEquals(emptyList(), plan.due(at(7, 21, 45), null, null, { "" }, { "" }))
    assertFalse(EveningNotifications.plan(at(7, 12), schedule, log, summaries, nights = 1).any { it.task == BedtimeTask.HeadsUp })
  }
}
