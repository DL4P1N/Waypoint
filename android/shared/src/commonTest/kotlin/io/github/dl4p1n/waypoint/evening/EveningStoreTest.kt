package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.evening.PreferenceEntity
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * Work hours, bedtime and the summaries on the shared database, as the iPhone opens it, writing what the Android app's
 * EveningRepository writes. Made-up hours from home (no commute). Dec 7 2026 is a Monday.
 */
class EveningStoreTest {
  private var now = LocalDateTime(2026, 12, 7, 12, 0)

  @Test
  fun work_hours_are_kept_as_the_pc_keeps_them() = withStore { db, store ->
    assertEquals(Work.QUESTION, store.setWeekly(emptyList(), LocalTime(8, 0), LocalTime(16, 0)).text)
    assertEquals("Work saved: Tuesday, Thursday, 8:00 AM to 4:00 PM.", store.setWeekly(listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0)).text)
    assertEquals(listOf("Tuesday" to "08:00", "Thursday" to "08:00"), db.evening().weekly().map { it.day to it.startTime })
    assertEquals(listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY), store.observeWeekly().first().map { it.day })

    assertEquals("Off work Tuesday, Dec 8.", store.setDayOff(LocalDate(2026, 12, 8)).text)
    assertEquals(emptyList(), store.shiftsOn(LocalDate(2026, 12, 8)))
    assertEquals("Tuesday, Dec 8 is back to the usual hours.", store.removeDate(LocalDate(2026, 12, 8)).text)
    assertTrue(store.removeDate(LocalDate(2026, 12, 8)).isAnswer)

    assertEquals(15, store.commuteMinutes())
    assertEquals("Commute saved: 0 minutes.", store.setWorkFromHome(true).text)
    assertEquals(0, store.commuteMinutes())
    assertEquals("0", db.evening().preference(PreferenceEntity.uidFor(Work.COMMUTE_KEY))!!.value)

    // No made-up rate: none until it's set, so the box starts empty.
    assertNull(store.hourlyRateCents())
    assertEquals("", Work.rateText(store.hourlyRateCents()))
    assertEquals(Work.RATE_HINT, store.setHourlyRate(0).text)
    store.setHourlyRate(1_550)
    assertEquals("15.5", store.preference(Work.HOURLY_RATE_KEY))
    assertEquals(1_550L, store.hourlyRateCents())
    assertEquals("15.50", Work.rateText(store.hourlyRateCents()))
  }

  @Test
  fun the_money_numbers_are_the_synced_preferences_the_pc_reads() = withStore { _, store ->
    assertEquals(MoneyNumbers.USUAL, store.observeMoneyNumbers().first())
    assertTrue(store.setMoneyNumber(MoneyNumber.TakeHome, "0.86").isAnswer)
    assertEquals("Take-home share is back to 86%, for estimating paychecks from your shifts.", store.setMoneyNumber(MoneyNumber.TakeHome, "").text)
    assertNull(store.preference("take_home_percent"), "Clearing a box that was never set saves nothing")

    store.setMoneyNumber(MoneyNumber.TakeHome, "84.5")
    store.setMoneyNumber(MoneyNumber.PayLag, "0")
    store.setMoneyNumber(MoneyNumber.CheckingMinimum, "0")
    store.setMoneyNumber(MoneyNumber.CushionTarget, "1000")
    assertEquals("84.5", store.preference("take_home_percent"))
    assertEquals(MoneyNumbers("84.5", 0, 0, 100_000), store.observeMoneyNumbers().first())

    store.setMoneyNumber(MoneyNumber.CushionTarget, " ")
    assertEquals("", store.preference("cushion_target_cents"))
    assertEquals(50_000, store.observeMoneyNumbers().first().cushionTargetCents)
  }

  @Test
  fun bedtime_choices_are_the_synced_preference_the_pc_reads() = withStore { _, store ->
    assertEquals(BedtimeChoices.NONE, store.choices())
    assertEquals("Sleep has to be between 5 and 12 hours.", store.setChoices(BedtimeChoices(sleepHours = 3.0)))
    assertNull(store.setChoices(BedtimeChoices(sleepHours = 7.5, eveningStepName = "Made up stretch")))
    assertEquals(7.5, store.bedtimeSettings().sleepHours)
    assertEquals("Made up stretch", store.observeChoices().first().eveningStepName)
    assertTrue(store.preference(BedtimeChoices.KEY)!!.startsWith("{\"SleepHours\":7.5,"))
  }

  @Test
  fun a_night_shift_from_the_day_before_is_busy_until_it_ends() = withStore { db, store ->
    store.setWorkFromHome(true)
    store.setWeekly(listOf(DayOfWeek.MONDAY), LocalTime(22, 0), LocalTime(9, 30))
    db.items().insert(ItemEntity(kind = ItemKind.Deadline.name, title = "Made up essay", dueDate = "2026-12-08"))
    store.setWeekOn(false)

    val briefing = store.notifications(nights = 2).single { it.kind == NotificationKind.Briefing && it.at.date == LocalDate(2026, 12, 8) }
    assertEquals("Due today: Made up essay\nStudy window: 9:30 AM to 10:30 AM for Made up essay (Tue)", briefing.body)
  }

  @Test
  fun the_night_is_planned_from_work_hours_and_its_notifications_listed() = withStore { db, store ->
    store.setWorkFromHome(true)
    store.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    db.items().insert(ItemEntity(kind = ItemKind.Deadline.name, title = "Made up essay", dueDate = "2026-12-08"))
    store.setWeekOn(false)

    assertEquals("Bed by 11:15 PM for work.", store.describeTonight())
    val list = store.notifications(nights = 2)
    assertEquals(7, list.count { it.kind == NotificationKind.Stage })
    assertEquals(LocalDateTime(2026, 12, 7, 21, 45), list.first().at)
    val briefing = list.single { it.kind == NotificationKind.Briefing && it.at == LocalDateTime(2026, 12, 8, 7, 30) }
    assertEquals("Due today: Made up essay\nStudy window: 4:00 PM to 5:00 PM for Made up essay (Tue)", briefing.body)

    // Shown by the system: it isn't sent again by a check at that moment, nor listed again.
    assertTrue(store.delivered(list.first().id))
    now = LocalDateTime(2026, 12, 7, 21, 45)
    assertEquals(emptyList(), store.checkDue())
    assertTrue(store.notifications(nights = 1).none { it.task == BedtimeTask.HeadsUp })
  }

  @Test
  fun tonight_is_checked_off_snoozed_and_skipped() = withStore { _, store ->
    store.setWorkFromHome(true)
    store.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    now = LocalDateTime(2026, 12, 7, 22, 0)

    val stage = store.checkDue().single() as EveningNotice.Stage
    assertEquals(BedtimeTask.EveningStep, stage.task)
    assertNull(store.nextAt()?.takeIf { it <= now })

    assertNotNull(store.tonight())
    assertEquals("Checked off brush teeth. Left tonight: evening step, wind-down step, save project.", store.markStep("teeth", true).text)
    assertEquals(setOf(BedtimeRoutine.TEETH), store.marks(LocalDate(2026, 12, 8)))
    assertEquals("Which one? Tonight's list is evening step, wind-down step, brush teeth, save project.", store.markStep("laundry", true).text)
    assertTrue(store.snapshot().tonightLine.startsWith("Bed by 11:15 PM for work. Left tonight:"))

    assertEquals("Bedtime reminder back in 15 minutes.", store.snooze().text)
    assertEquals(LocalDateTime(2026, 12, 7, 22, 15), store.local.snoozedUntil)
    assertEquals(BedtimeRoutine.SKIPPED, store.skip().text)
    assertNull(store.local.snoozedUntil)
    assertTrue(store.notifications(nights = 1).isEmpty())
  }

  @Test
  fun a_night_with_no_morning_shift_has_nothing_planned() = withStore { _, store ->
    store.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(13, 0), LocalTime(17, 0))
    assertEquals(BedtimeRoutine.NOTHING_TONIGHT, store.describeTonight())
    assertEquals(BedtimeRoutine.NOTHING_TONIGHT, store.snooze().text)
    assertTrue(store.snooze().isAnswer)
  }

  @Test
  fun a_class_from_the_calendar_plans_the_night() = withStore(
    calendar =
      object : EveningCalendar {
        override suspend fun firstMorning(day: LocalDate, zone: TimeZone): MorningCommitment? =
          if (day == LocalDate(2026, 12, 8)) MorningCommitment(LocalDateTime(2026, 12, 8, 9, 30), "CS 101", 15) else null

        override suspend fun classesOn(day: LocalDate, zone: TimeZone): List<BriefingClass> =
          if (day == LocalDate(2026, 12, 8)) listOf(BriefingClass("CS 101", LocalTime(9, 30))) else emptyList()
      }
  ) { _, store ->
    assertEquals("Bed by 12:30 AM for CS 101.", store.describeTonight())
    store.setWeekOn(false)
    val briefing = store.notifications(nights = 2).single { it.kind == NotificationKind.Briefing && it.id == "briefing:2026-12-08" }
    assertEquals("Class: CS 101 at 9:30 AM", briefing.body)
  }

  @Test
  fun one_bedtime_schedule_reads_the_calendar_once() {
    val calendar =
      object : EveningCalendar {
        var reads = 0
        var perDay = 0

        override suspend fun firstMorning(day: LocalDate, zone: TimeZone): MorningCommitment? {
          perDay++
          return null
        }

        // Stands in for one read of the whole schedule (commitments()) per build.
        override suspend fun firstMornings(days: List<LocalDate>, zone: TimeZone): Map<LocalDate, MorningCommitment?> {
          reads++
          return days.associateWith { null }
        }
      }
    withStore(calendar) { _, store ->
      store.bedtimeSchedule()
      assertEquals(1, calendar.reads)
      store.bedtimeSchedule()
      assertEquals(2, calendar.reads)
      assertEquals(0, calendar.perDay)
    }
  }

  private fun withStore(calendar: EveningCalendar = EveningCalendar.NONE, block: suspend (WaypointDatabase, EveningStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC }, calendar)) }
    } finally {
      db.close()
    }
  }
}
