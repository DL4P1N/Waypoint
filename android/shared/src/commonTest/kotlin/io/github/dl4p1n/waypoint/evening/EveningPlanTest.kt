package io.github.dl4p1n.waypoint.evening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * The evening and morning checks at one moment, with a made-up 8 AM shift from home on Tuesdays. Dec 7 2026 is a
 * Monday. Ported from the Android app.
 */
class EveningPlanTest {
  private class Log : SummaryLog {
    override var briefingOn = true
    override var weekOn = true
    override var lastBriefing: LocalDate? = null
    override var lastWeek: LocalDate? = null
  }

  private val shift = { day: LocalDate -> if (day.dayOfWeek == DayOfWeek.TUESDAY) WorkShift(day, LocalTime(8, 0), LocalTime(16, 0), 0) else null }

  private fun plan(log: Log = Log(), bedtime: BedtimeLog = MemoryBedtimeLog(), settings: BedtimeSettings = BedtimeSettings()) =
    EveningPlan(BedtimeSchedule(settings, firstShift = shift), bedtime, log)

  private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime(2026, 12, day, hour, minute)

  @Test
  fun a_stage_goes_out_with_its_buttons_and_never_twice() {
    val plan = plan()
    // Bed at 11:15 PM Monday: the heads-up is at 9:45 PM.
    val first = plan.due(at(7, 21, 45), null, null, { "" }, { "" })
    val stage = first.single() as EveningNotice.Stage
    assertEquals(BedtimeTask.HeadsUp, stage.task)
    assertEquals("Choose one last thing to finish", stage.headline)
    assertEquals(LocalDate(2026, 12, 8), stage.morning)
    assertEquals(emptyList<EveningNotice>(), plan.due(at(7, 21, 46), null, null, { "" }, { "" }))
    val wind = plan.due(at(7, 22, 0), null, null, { "" }, { "" }).single() as EveningNotice.Stage
    assertEquals(BedtimeTask.EveningStep, wind.task)
    assertEquals("Evening step", wind.step)
    val saveSpot = plan.due(at(7, 22, 15), null, null, { "" }, { "" }).single() as EveningNotice.Stage
    assertTrue(saveSpot.saveSpot)
  }

  @Test
  fun a_spot_saved_tonight_quiets_the_save_spot_stage() {
    val plan = plan()
    plan.due(at(7, 22, 0), null, null, { "" }, { "" })
    assertEquals(emptyList<EveningNotice>(), plan.due(at(7, 22, 15), lastSpotSaved = at(7, 22, 10), null, { "" }, { "" }))
  }

  @Test
  fun the_briefing_and_the_week_go_once_and_can_be_turned_off() {
    val log = Log().apply { lastWeek = LocalDate(2026, 12, 6) }
    val plan = plan(log)
    val morning = plan.due(at(7, 7, 30), null, null, { "Made up briefing" }, { "" })
    assertEquals(listOf(EveningNotice.Summary("Today", "Made up briefing", week = false)), morning)
    assertEquals(LocalDate(2026, 12, 7), log.lastBriefing)
    assertEquals(emptyList<EveningNotice>(), plan.due(at(7, 8, 0), null, null, { "again" }, { "" }))

    val off = Log().apply { briefingOn = false; lastWeek = LocalDate(2026, 12, 6) }
    assertEquals(emptyList<EveningNotice>(), plan(off).due(at(7, 7, 30), null, null, { "x" }, { "" }))

    val week = plan(Log()).due(at(13, 18, 0), null, null, { "" }, { "Made up week" })
    assertEquals(listOf(EveningNotice.Summary("Your week", "Made up week", week = true)), week)
  }

  @Test
  fun the_alarm_looks_again_at_whatever_comes_first() {
    val plan = plan()
    assertEquals(at(7, 7, 30), plan.nextAt(at(7, 6, 0)))
    assertEquals(at(7, 21, 45), plan.nextAt(at(7, 12, 0)))
    val off = plan(Log().apply { briefingOn = false; weekOn = false })
    assertEquals(at(7, 21, 45), off.nextAt(at(7, 6, 0)))
  }

  @Test
  fun a_quiet_night_holds_the_briefing_until_it_ends() {
    val log = Log()
    val settings = BedtimeSettings(quietAfterWrapUp = true)
    // A 6 AM shift from home: bed at 9:15 PM, the night ends at 5:15 AM. Make the night end after 7:30 instead.
    val late = { day: LocalDate -> if (day.dayOfWeek == DayOfWeek.TUESDAY) WorkShift(day, LocalTime(9, 0), LocalTime(16, 0), 0) else null }
    val plan = EveningPlan(BedtimeSchedule(settings.copy(sleepHours = 9.5), firstShift = late), MemoryBedtimeLog(), log)
    // Bed at 10:45 PM Monday, night ends 8:15 AM Tuesday.
    assertEquals(emptyList<EveningNotice>(), plan.due(at(8, 7, 30), null, null, { "x" }, { "" }).filterIsInstance<EveningNotice.Summary>())
    assertEquals(at(8, 8, 15), plan.nextAt(at(8, 7, 30)))
    assertEquals(1, plan.due(at(8, 8, 15), null, null, { "x" }, { "" }).filterIsInstance<EveningNotice.Summary>().size)
  }

  @Test
  fun skipping_the_night_ends_its_stages() {
    val log = MemoryBedtimeLog()
    val plan = plan(bedtime = log)
    for (task in BedtimeTask.entries) log.markSent(LocalDate(2026, 12, 8), task)
    assertEquals(emptyList<EveningNotice>(), plan.due(at(7, 22, 0), null, null, { "" }, { "" }))
    assertEquals(at(8, 7, 30), plan.nextAt(at(7, 22, 0)))
  }
}
