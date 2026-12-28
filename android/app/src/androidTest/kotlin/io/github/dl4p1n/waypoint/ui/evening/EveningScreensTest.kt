package io.github.dl4p1n.waypoint.ui.evening

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.BedtimePlan
import io.github.dl4p1n.waypoint.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.evening.BedtimeStatus
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.evening.RoutineStep
import io.github.dl4p1n.waypoint.evening.WeeklyHours
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.evening.WorkDate
import io.github.dl4p1n.waypoint.evening.WorkShift
import io.github.dl4p1n.waypoint.ui.settings.BedtimeSectionContent
import io.github.dl4p1n.waypoint.ui.settings.BedtimeTags
import io.github.dl4p1n.waypoint.ui.settings.BedtimeWords
import io.github.dl4p1n.waypoint.ui.settings.BudgetSectionContent
import io.github.dl4p1n.waypoint.ui.settings.MoneyNumberTags
import io.github.dl4p1n.waypoint.ui.settings.SummariesSectionContent
import io.github.dl4p1n.waypoint.ui.settings.SummariesTags
import io.github.dl4p1n.waypoint.ui.settings.WorkActions
import io.github.dl4p1n.waypoint.ui.settings.WorkSectionContent
import io.github.dl4p1n.waypoint.ui.settings.WorkTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Work hours and Bedtime, the summaries' switches, and tonight's card, with made-up hours. */
@RunWith(AndroidJUnit4::class)
class EveningScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val today = LocalDate(2026, 12, 7)
  private val calls = ArrayList<String>()

  private val actions =
    object : WorkActions {
      override suspend fun setWeekly(days: List<DayOfWeek>, start: LocalTime, end: LocalTime) =
        EveningReply(Work.weeklySaved(days, start, end)).also { calls += "weekly $days $start $end" }

      override suspend fun removeWeekly(day: DayOfWeek) = EveningReply(Work.weeklyRemoved(listOf(day))).also { calls += "remove $day" }

      override suspend fun putWeeklyBack(hours: WeeklyHours) = EveningReply(Work.weeklySaved(listOf(hours.day), hours.start, hours.end)).also { calls += "back ${hours.day}" }

      override suspend fun addShift(date: LocalDate, start: LocalTime, end: LocalTime) = EveningReply(Work.shiftSaved(date, start, end)).also { calls += "shift $date $start $end" }

      override suspend fun setDayOff(date: LocalDate) = EveningReply(Work.dayOffSaved(date)).also { calls += "off $date" }

      override suspend fun removeDate(date: LocalDate) = EveningReply(Work.dateRemoved(date))

      override suspend fun putDatesBack(dates: List<WorkDate>) = EveningReply("")

      override suspend fun setWorkFromHome(remote: Boolean) = EveningReply(Work.commuteSaved(if (remote) 0 else 15)).also { calls += "remote $remote" }

      override suspend fun setHourlyRate(cents: Long?) =
        (if (Work.rateProblem(cents)) EveningReply(Work.RATE_HINT, true) else EveningReply(Work.rateSaved(cents!!))).also { calls += "rate $cents" }

      override suspend fun setMoneyNumber(which: MoneyNumber, typed: String) =
        MoneyNumbers.typed(which, typed).let { EveningReply(it.text, it.value == null) }.also { calls += "$which $typed" }
    }

  private fun work(weekly: List<WeeklyHours> = emptyList()) =
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          WorkSectionContent(weekly, emptyList(), remote = false, rateCents = 2_000, today = today, actions = actions)
        }
      }
    }

  @Test
  fun the_take_home_share_and_days_to_payday_say_how_saving_went_under_their_boxes() {
    work()
    compose.onNodeWithTag(MoneyNumberTags.box(MoneyNumber.TakeHome)).performScrollTo().performTextReplacement("0.86")
    compose.onNodeWithTag(MoneyNumberTags.save(MoneyNumber.TakeHome)).performScrollTo().performClick()
    compose.onNodeWithTag(MoneyNumberTags.status(MoneyNumber.TakeHome)).assertTextEquals("Type it as a percent, like 86.")
    compose.onNodeWithTag(MoneyNumberTags.box(MoneyNumber.PayLag)).performScrollTo().performTextReplacement("5")
    compose.onNodeWithTag(MoneyNumberTags.save(MoneyNumber.PayLag)).performScrollTo().performClick()
    compose.onNodeWithTag(MoneyNumberTags.status(MoneyNumber.PayLag)).assertTextEquals("Payday is now 5 days after a pay period ends.")
    assertEquals(listOf("TakeHome 0.86", "PayLag 5"), calls)
  }

  @Test
  fun the_checking_minimum_can_be_zero_and_an_emptied_target_shows_the_usual_one() {
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) { BudgetSectionContent(MoneyNumbers(checkingMinimumCents = 20_000), actions::setMoneyNumber) }
      }
    }
    compose.onNodeWithText("200.00").assertIsDisplayed()
    compose.onNodeWithTag(MoneyNumberTags.box(MoneyNumber.CheckingMinimum)).performTextReplacement("0")
    compose.onNodeWithTag(MoneyNumberTags.save(MoneyNumber.CheckingMinimum)).performClick()
    compose.onNodeWithTag(MoneyNumberTags.status(MoneyNumber.CheckingMinimum)).assertTextEquals("Checking minimum is now \$0.00.")
    compose.onNodeWithTag(MoneyNumberTags.box(MoneyNumber.CushionTarget)).performTextReplacement("")
    compose.onNodeWithTag(MoneyNumberTags.save(MoneyNumber.CushionTarget)).performClick()
    compose.onNodeWithTag(MoneyNumberTags.status(MoneyNumber.CushionTarget)).assertTextEquals("Cushion target is back to \$500.00.")
    compose.onNodeWithText("500.00").assertIsDisplayed()
  }

  @Test
  fun regular_hours_need_a_day_then_save_from_one_box() {
    work()
    compose.onNodeWithText(Work.NO_WEEKLY).assertIsDisplayed()
    compose.onNodeWithTag(WorkTags.WEEKLY_START).performTextInput("9-5")
    compose.onNodeWithTag(WorkTags.WEEKLY_SAVE).performClick()
    compose.onNodeWithText(Work.PICK_A_DAY).assertIsDisplayed()

    compose.onNodeWithTag(WorkTags.day(DayOfWeek.MONDAY)).performClick()
    compose.onNodeWithTag(WorkTags.day(DayOfWeek.WEDNESDAY)).performClick()
    compose.onNodeWithTag(WorkTags.WEEKLY_SAVE).performClick()
    compose.waitForIdle()
    assertEquals(listOf("weekly [MONDAY, WEDNESDAY] 09:00 17:00"), calls)
    compose.onNodeWithText("Work saved: Monday, Wednesday, 9:00 AM to 5:00 PM.").assertIsDisplayed()
  }

  @Test
  fun a_removed_day_comes_back_with_undo() {
    work(listOf(WeeklyHours(DayOfWeek.MONDAY, LocalTime(9, 0), LocalTime(17, 0))))
    compose.onNodeWithText("Monday  9:00 AM to 5:00 PM").assertIsDisplayed()
    compose.onNodeWithTag(WorkTags.REMOTE).performScrollTo()
    compose.onNodeWithText("×").performClick()
    compose.onNodeWithText("Off your regular hours: Monday.").assertIsDisplayed()
    compose.onNodeWithText("Undo").performClick()
    compose.waitForIdle()
    assertEquals(listOf("remove MONDAY", "back MONDAY"), calls)
  }

  @Test
  fun a_shift_a_day_off_working_from_home_and_pay() {
    work()
    compose.onNodeWithTag(WorkTags.SHIFT_START).performScrollTo().performTextInput("7am")
    compose.onNodeWithTag(WorkTags.SHIFT_END).performTextInput("11am")
    compose.onNodeWithTag(WorkTags.ADD_SHIFT).performClick()
    compose.onNodeWithTag(WorkTags.DAY_OFF).performClick()
    compose.onNodeWithTag(WorkTags.REMOTE).performScrollTo().performClick()
    compose.onNodeWithTag(WorkTags.RATE).performScrollTo().performTextClearance()
    compose.onNodeWithTag(WorkTags.RATE).performTextInput("lots")
    compose.onNodeWithTag(WorkTags.RATE_SAVE).performClick()
    compose.onNodeWithTag(WorkTags.RATE_HINT).assertIsDisplayed()
    compose.onNodeWithTag(WorkTags.RATE).performTextClearance()
    compose.onNodeWithTag(WorkTags.RATE).performTextInput("21.50")
    compose.onNodeWithTag(WorkTags.RATE_SAVE).performClick()
    compose.waitForIdle()
    assertEquals(listOf("shift 2026-12-07 07:00 11:00", "off 2026-12-07", "remote true", "rate null", "rate 2150"), calls)
    compose.onNodeWithTag(WorkTags.STATUS).assertIsDisplayed()
  }

  @Test
  fun bedtime_ticks_save_at_once_and_save_checks_the_boxes() {
    val saved = ArrayList<BedtimeChoices>()
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          BedtimeSectionContent(BedtimeSettings(), BedtimeChoices.NONE, "Bed by 11:15 PM for work.") { saved += it; it.problem() }
        }
      }
    }
    compose.onNodeWithTag(BedtimeTags.TONIGHT).assertIsDisplayed()
    compose.onNodeWithTag(BedtimeTags.EVENING_ON).performClick()
    compose.waitForIdle()
    assertEquals(false, saved.single().eveningStep)
    assertEquals(8.0, saved.single().sleepHours!!, 0.0)

    compose.onNodeWithTag(BedtimeTags.SLEEP).performTextClearance()
    compose.onNodeWithTag(BedtimeTags.SLEEP).performTextInput("lots")
    compose.onNodeWithTag(BedtimeTags.SAVE).performScrollTo().performClick()
    compose.onNodeWithText(BedtimeWords.SLEEP_HINT).assertIsDisplayed()

    compose.onNodeWithTag(BedtimeTags.SLEEP).performScrollTo().performTextClearance()
    compose.onNodeWithTag(BedtimeTags.SLEEP).performTextInput("7.5")
    compose.onNodeWithTag(BedtimeTags.LATEST).performTextClearance()
    compose.onNodeWithTag(BedtimeTags.LATEST).performTextInput("12:30 AM")
    compose.onNodeWithTag(BedtimeTags.EVENING_NAME).performTextClearance()
    compose.onNodeWithTag(BedtimeTags.EVENING_NAME).performTextInput("Made up stretch")
    compose.onNodeWithTag(BedtimeTags.STEPS).performScrollTo().performTextInput("Pack the bag\n\npack the bag")
    compose.onNodeWithTag(BedtimeTags.SAVE).performScrollTo().performClick()
    compose.waitForIdle()
    val last = saved.last()
    assertEquals(7.5, last.sleepHours!!, 0.0)
    assertEquals("00:30", last.latestBedtime)
    assertEquals("Made up stretch", last.eveningStepName)
    assertEquals(listOf("Pack the bag"), last.routineSteps)
    compose.onNodeWithText(BedtimeWords.SAVED).assertIsDisplayed()
  }

  @Test
  fun bedtime_reminders_is_a_switch_of_its_own() {
    var settings by mutableStateOf(BedtimeSettings())
    val saved = ArrayList<BedtimeChoices>()
    compose.setContent {
      WaypointTheme {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          BedtimeSectionContent(settings, BedtimeChoices.NONE, "", setReminders = { settings = settings.copy(reminders = it) }) { saved += it; null }
        }
      }
    }
    compose.onNodeWithTag(BedtimeTags.REMINDERS).assertIsOn().performClick()
    compose.onNodeWithTag(BedtimeTags.REMINDERS).assertIsOff()
    assertEquals(false, settings.reminders)
    assertEquals(emptyList<BedtimeChoices>(), saved)
  }

  @Test
  fun the_summaries_switch_on_and_off() {
    var morning = true
    compose.setContent { WaypointTheme { SummariesSectionContent(morning = morning, sunday = false, onMorning = { morning = it }, onSunday = {}) } }
    compose.onNodeWithTag(SummariesTags.MORNING).assertIsOn()
    compose.onNodeWithTag(SummariesTags.SUNDAY).assertIsOff()
    compose.onNodeWithTag(SummariesTags.MORNING).performClick()
    assertEquals(false, morning)
  }

  @Test
  fun tonights_card_checks_steps_and_offers_the_three_buttons() {
    val plan =
      BedtimePlan(
        LocalDateTime(2026, 12, 7, 23, 15),
        LocalDateTime(2026, 12, 8, 7, 15),
        null,
        WorkShift(LocalDate(2026, 12, 8), LocalTime(8, 0), LocalTime(16, 0), 0),
        LocalDate(2026, 12, 8),
      )
    val status = BedtimeStatus(plan, listOf(RoutineStep("Made up stretch", false), RoutineStep("Brush teeth", true)))
    val pressed = ArrayList<String>()
    compose.setContent {
      WaypointTheme {
        TonightCardContent(status, onStep = { s, d -> pressed += "$s $d" }, onSaveSpot = { pressed += "spot" }, onNotNow = { pressed += "not now" }, onSkip = { pressed += "skip" })
      }
    }
    compose.onNodeWithText("Bed by 11:15 PM for work").assertIsDisplayed()
    compose.onNodeWithTag(TonightTags.step("Brush teeth")).assertIsOn()
    compose.onNodeWithTag(TonightTags.step("Made up stretch")).performClick()
    compose.onNodeWithTag(TonightTags.SAVE_SPOT).performClick()
    compose.onNodeWithTag(TonightTags.NOT_NOW).performClick()
    compose.onNodeWithTag(TonightTags.SKIP).performClick()
    assertEquals(listOf("Made up stretch true", "spot", "not now", "skip"), pressed)
  }
}
