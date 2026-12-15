package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.plan.PlannedReminder
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** The shared quick-capture reader (the Android app's QuickCaptureTest, on both phones), always against a fixed clock: Monday, Nov 2, 2026, at 10:00 in the morning. */
class QuickCaptureTest {
  private val monday = LocalDate(2026, 11, 2)
  private val now: LocalDateTime = LocalDateTime(monday, LocalTime(10, 0))

  private fun read(text: String, at: LocalDateTime = now): Capture =
    when (val result = QuickCapture.parse(text, at)) {
      is CaptureResult.Added -> result.capture
      else -> throw AssertionError("Expected an item from \"$text\", got $result")
    }

  private fun hint(text: String): String = (QuickCapture.parse(text, now) as CaptureResult.Hint).message

  private fun day(offset: Long) = monday.plusDays(offset)

  private fun time(hour: Int, minute: Int = 0) = LocalTime(hour, minute)

  // Plain text

  @Test
  fun empty_text_is_ignored() {
    assertEquals(CaptureResult.Empty, QuickCapture.parse("   ", now))
    assertEquals(CaptureResult.Empty, QuickCapture.parse("", now))
  }

  @Test
  fun plain_text_is_a_task_with_no_date() {
    val capture = read("  call the made up bank  ")

    assertEquals(ItemKind.Task, capture.kind)
    assertEquals("Call the made up bank", capture.title)
    assertNull(capture.date)
    assertNull(capture.time)
    assertEquals("Added Call the made up bank to To do, with no date", capture.confirmation)
  }

  @Test
  fun a_title_keeps_its_own_capitals() {
    assertEquals("iPhone case", read("iPhone case").title)
    assertEquals("NASA poster", read("NASA poster").title)
  }

  @Test
  fun numbers_that_are_not_times_stay_in_the_title() {
    val capture = read("buy 4 apples")

    assertEquals("Buy 4 apples", capture.title)
    assertNull(capture.time)
    assertEquals(ItemKind.Task, capture.kind)
  }

  @Test
  fun words_that_contain_day_names_are_left_alone() {
    assertNull(read("plan the wedding").date)
    assertNull(read("buy sun cream").date)
    assertEquals("Buy sun cream", read("buy sun cream").title)
  }

  // Dates

  @Test
  fun today_and_tomorrow() {
    assertEquals(day(0), read("water plants today").date)
    assertEquals(day(1), read("water plants tomorrow").date)
    assertEquals(day(1), read("water plants tmrw").date)
    assertEquals(day(2), read("water plants the day after tomorrow").date)
    assertEquals("Water plants", read("water plants the day after tomorrow").title)
  }

  @Test
  fun a_date_alone_makes_a_dated_task() {
    val capture = read("return library book tomorrow")

    assertEquals(ItemKind.Task, capture.kind)
    assertEquals("Return library book", capture.title)
    assertEquals("Added Return library book to To do, for Tue, Nov 3", capture.confirmation)
  }

  @Test
  fun weekday_names_mean_the_next_one() {
    assertEquals(day(4), read("call the made up dentist friday").date)
    assertEquals(day(4), read("call the made up dentist on Friday").date)
    assertEquals(day(1), read("pay rent tuesday").date)
    assertEquals(day(6), read("pay rent this sunday").date)
    assertEquals("Call the made up dentist", read("call the made up dentist on Friday").title)
  }

  @Test
  fun todays_own_weekday_name_means_today_and_next_means_a_week_on() {
    assertEquals(day(0), read("stretch monday").date)
    assertEquals(day(7), read("stretch next monday").date)
    assertEquals(day(4), read("stretch next friday").date)
  }

  @Test
  fun short_weekday_names_need_a_lead_word_or_to_end_the_line() {
    assertEquals(day(4), read("call grandma on fri").date)
    assertEquals(day(2), read("call grandma wed").date)
    assertEquals(day(3), read("call grandma next thu").date)
    assertNull(read("sat on the bench").date)
  }

  @Test
  fun slashed_dates() {
    assertEquals(LocalDate(2026, 11, 14), read("book club 11/14").date)
    assertEquals(LocalDate(2027, 1, 5), read("book club 1/5/2027").date)
    assertEquals(LocalDate(2027, 1, 5), read("book club 1/5/27").date)
    assertEquals("Book club", read("book club 11/14").title)
  }

  @Test
  fun iso_dates() {
    val capture = read("renew the made up passport 2026-11-14")

    assertEquals(LocalDate(2026, 11, 14), capture.date)
    assertEquals("Renew the made up passport", capture.title)
  }

  @Test
  fun month_names() {
    assertEquals(LocalDate(2026, 11, 14), read("party Nov 14").date)
    assertEquals(LocalDate(2026, 11, 14), read("party november 14th").date)
    assertEquals(LocalDate(2026, 12, 3), read("party 3rd of December").date)
    assertEquals(LocalDate(2027, 3, 1), read("party March 1, 2027").date)
    assertEquals("Party", read("party Nov 14").title)
  }

  @Test
  fun a_date_long_gone_this_year_means_next_year() {
    assertEquals(LocalDate(2027, 3, 5), read("dentist 3/5").date)
    // Only a few weeks back still means this year, as on the PC.
    assertEquals(LocalDate(2026, 10, 20), read("dentist 10/20").date)
  }

  @Test
  fun in_some_days_or_weeks() {
    assertEquals(day(3), read("check the made up parcel in 3 days").date)
    assertEquals(day(14), read("check the made up parcel in two weeks").date)
    assertEquals(day(7), read("check the made up parcel in a week").date)
    assertEquals("Check the made up parcel", read("check the made up parcel in 3 days").title)
  }

  @Test
  fun a_date_is_never_made_up() {
    val capture = read("think about the trip")

    assertNull(capture.date)
    assertNull(capture.recurrence)
  }

  @Test
  fun an_impossible_date_asks_for_another() {
    assertEquals("Try a day like today, tomorrow, friday, 11/14, or 2026-11-14.", hint("party 13/45"))
    assertEquals(CaptureWords.DATE_HINT, hint("party 2/30"))
    assertEquals(CaptureWords.DATE_HINT, hint("party 2026-02-30"))
    assertEquals(CaptureWords.DATE_HINT, hint("rent on the 40th of each month"))
  }

  // Times

  @Test
  fun tomorrow_at_3pm() {
    val capture = read("tomorrow 3pm call the made up bank")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals("Call the made up bank", capture.title)
    assertEquals(day(1), capture.date)
    assertEquals(time(15), capture.time)
    assertEquals("Added Call the made up bank to To do, for Tue, Nov 3 at 3:00 PM", capture.confirmation)
  }

  @Test
  fun times_with_am_pm_and_minutes() {
    assertEquals(time(15, 30), read("call 3:30pm tomorrow").time)
    assertEquals(time(15, 30), read("call 3:30 p.m. tomorrow").time)
    assertEquals(time(9), read("call 9am tomorrow").time)
    assertEquals(time(0, 15), read("call 12:15am tomorrow").time)
    assertEquals(time(12), read("call 12pm tomorrow").time)
  }

  @Test
  fun twenty_four_hour_times() {
    assertEquals(time(15, 30), read("call 15:30 tomorrow").time)
    assertEquals(time(9, 5), read("call 09:05 tomorrow").time)
    assertEquals(time(0, 0), read("call 00:00 tomorrow").time)
  }

  @Test
  fun noon_and_midnight() {
    assertEquals(time(12), read("lunch with a made up friend at noon tomorrow").time)
    assertEquals(time(0), read("lock up at midnight tomorrow").time)
    assertEquals("Lunch with a made up friend", read("lunch with a made up friend at noon tomorrow").title)
  }

  @Test
  fun at_4_means_the_next_sensible_4_oclock() {
    val capture = read("call mom at 4")

    assertEquals(day(0), capture.date)
    assertEquals(time(16), capture.time)
    assertEquals("Call mom", capture.title)
  }

  @Test
  fun at_9_means_this_evening_once_the_morning_has_gone() {
    assertEquals(time(21), read("call mom at 9").time)
    assertEquals(day(0), read("call mom at 9").date)
    assertEquals(time(9), read("call mom at 9", LocalDateTime(monday, LocalTime(7, 0))).time)
  }

  @Test
  fun at_an_hour_already_gone_today_means_tomorrow() {
    val capture = read("call mom at 4", LocalDateTime(monday, LocalTime(17, 0)))

    assertEquals(day(1), capture.date)
    assertEquals(time(16), capture.time)
  }

  @Test
  fun at_an_hour_with_a_day_takes_the_sensible_half() {
    assertEquals(time(16), read("call mom tomorrow at 4").time)
    assertEquals(time(9), read("call mom tomorrow at 9").time)
    assertEquals(time(12), read("call mom tomorrow at 12").time)
    assertEquals(time(19), read("call mom tomorrow at 7").time)
    assertEquals(time(16, 30), read("call mom tomorrow at 4:30").time)
  }

  @Test
  fun morning_and_evening_settle_which_half() {
    assertEquals(time(7), read("run tomorrow at 7 in the morning").time)
    assertEquals(time(21), read("call mom tomorrow at 9 in the evening").time)
    assertEquals(time(23), read("lock up at 11 tonight").time)
    assertEquals(day(0), read("lock up at 11 tonight").date)
    assertEquals("Run", read("run tomorrow at 7 in the morning").title)
  }

  @Test
  fun a_time_alone_is_today_or_tomorrow_once_it_has_passed() {
    assertEquals(day(0), read("take the made up pills 3pm").date)
    assertEquals(day(1), read("take the made up pills 8am").date)
  }

  @Test
  fun in_minutes_and_hours() {
    val soon = read("check the oven in 20 minutes")
    assertEquals(day(0), soon.date)
    assertEquals(time(10, 20), soon.time)
    assertEquals(ItemKind.Reminder, soon.kind)
    assertEquals("Check the oven", soon.title)

    assertEquals(time(12), read("move the car in 2 hours").time)
    assertEquals(time(10, 30), read("move the car in half an hour").time)
    assertEquals(time(11), read("move the car in an hour").time)
    assertEquals(day(1), read("move the car in 3 hours", LocalDateTime(monday, LocalTime(22, 30))).date)
  }

  @Test
  fun an_impossible_time_asks_for_another() {
    assertEquals("Try a time like 3pm or 15:30.", hint("call at 25"))
    assertEquals(CaptureWords.TIME_HINT, hint("call at 4:75"))
    assertEquals(CaptureWords.TIME_HINT, hint("call 13pm"))
    assertEquals(CaptureWords.TIME_HINT, hint("call 24:30"))
  }

  // Reminders

  @Test
  fun remind_me_makes_a_reminder_at_nine_by_default() {
    val capture = read("remind me to call the made up landlord friday")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals("Call the made up landlord", capture.title)
    assertEquals(day(4), capture.date)
    assertNull(capture.time)
    assertEquals(listOf(PlannedReminder(LocalDateTime(day(4), LocalTime(9, 0)))), ReminderPlan.build(capture.kind, capture.date, capture.time, null, capture.repeatMinutes, now))
  }

  @Test
  fun remind_me_with_no_day_or_time_is_a_task_with_no_date() {
    val capture = read("remind me to buy stamps")

    assertEquals(ItemKind.Task, capture.kind)
    assertEquals("Buy stamps", capture.title)
    assertNull(capture.date)
  }

  @Test
  fun remind_me_can_come_anywhere() {
    val capture = read("Tomorrow at 9 remind me to email the made up advisor")

    assertEquals("Email the made up advisor", capture.title)
    assertEquals(day(1), capture.date)
    assertEquals(time(9), capture.time)
  }

  @Test
  fun keep_reminding_me_repeats_every_half_hour() {
    val capture = read("take the made up medicine at 3pm and keep reminding me until it's done")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals(30, capture.repeatMinutes)
    assertEquals("Take the made up medicine", capture.title)
    assertEquals(time(15), capture.time)
  }

  @Test
  fun keep_reminding_me_with_no_time_starts_in_half_an_hour() {
    val capture = read("keep reminding me to fill in the made up form")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals("Fill in the made up form", capture.title)
    assertEquals(30, capture.repeatMinutes)
    assertNull(capture.date)
    assertEquals(listOf(PlannedReminder(now.plusMinutes(30))), ReminderPlan.build(capture.kind, capture.date, capture.time, null, capture.repeatMinutes, now))
  }

  // Repeats

  @Test
  fun every_monday_is_a_weekly_reminder_on_the_next_monday() {
    val capture = read("take out the bins every monday")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals("Take out the bins", capture.title)
    assertEquals(Recurrence(RecurrenceUnit.Week), capture.recurrence)
    // Monday's nine o'clock has gone, so it starts next Monday.
    assertEquals(day(7), capture.date)
    assertEquals("Added Take out the bins to To do, every week, for Mon, Nov 9", capture.confirmation)
  }

  @Test
  fun every_monday_starts_today_when_todays_time_is_still_ahead() {
    assertEquals(day(0), read("take out the bins every monday at 7pm").date)
    assertEquals(day(0), read("take out the bins every monday", LocalDateTime(monday, LocalTime(8, 0))).date)
    assertEquals(day(3), read("piano every thursday at 5pm").date)
  }

  @Test
  fun daily_starts_tomorrow_once_todays_time_has_gone() {
    val capture = read("stretch daily at 8")

    assertEquals(Recurrence(RecurrenceUnit.Day), capture.recurrence)
    assertEquals(time(8), capture.time)
    assertEquals(day(1), capture.date)
    assertEquals("Added Stretch to To do, every day, for Tue, Nov 3 at 8:00 AM", capture.confirmation)
  }

  @Test
  fun every_day_and_weekly_and_monthly() {
    assertEquals(Recurrence(RecurrenceUnit.Day), read("water plants every day at 6pm").recurrence)
    assertEquals(day(0), read("water plants every day at 6pm").date)
    assertEquals(Recurrence(RecurrenceUnit.Week), read("call grandma weekly").recurrence)
    // Today's nine o'clock has gone, so it starts on Dec 2 and keeps the 2nd.
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 2), read("check the made up meter monthly").recurrence)
    assertEquals(LocalDate(2026, 12, 2), read("check the made up meter monthly").date)
  }

  @Test
  fun every_few_days_weeks_or_months() {
    assertEquals(Recurrence(RecurrenceUnit.Day, 3), read("water the cactus every 3 days").recurrence)
    assertEquals(Recurrence(RecurrenceUnit.Week, 2), read("change the sheets every 2 weeks").recurrence)
    assertEquals(Recurrence(RecurrenceUnit.Week, 2), read("change the sheets every other week").recurrence)
    assertEquals("Change the sheets", read("change the sheets every other week").title)
    assertEquals("Added Change the sheets to To do, every 2 weeks, for Mon, Nov 16", read("change the sheets every other week").confirmation)
  }

  @Test
  fun first_of_each_month() {
    val capture = read("pay the made up rent on the 1st of each month")

    assertEquals(ItemKind.Reminder, capture.kind)
    assertEquals("Pay the made up rent", capture.title)
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 1), capture.recurrence)
    assertEquals(LocalDate(2026, 12, 1), capture.date)
  }

  @Test
  fun the_31st_of_each_month_starts_on_this_months_last_day_and_keeps_the_31st() {
    val capture = read("send the made up invoice 31st of every month")

    assertEquals(LocalDate(2026, 11, 30), capture.date)
    assertEquals(Recurrence(RecurrenceUnit.Month, 1, 31), capture.recurrence)
  }

  @Test
  fun a_day_of_the_month_still_ahead_is_this_month() {
    assertEquals(LocalDate(2026, 11, 15), read("water filter every month on the 15th").date)
    assertEquals(LocalDate(2026, 11, 2), read("water filter the 2nd of each month at 5pm").date)
  }

  @Test
  fun a_repeat_with_a_date_starts_on_it() {
    val capture = read("piano lesson every week starting 11/12 at 4")

    assertEquals(LocalDate(2026, 11, 12), capture.date)
    assertEquals(time(16), capture.time)
    assertEquals(Recurrence(RecurrenceUnit.Week), capture.recurrence)
    assertEquals("Piano lesson", capture.title)
  }

  // Deadlines and exams

  @Test
  fun due_makes_a_deadline() {
    val capture = read("made up essay due friday")

    assertEquals(ItemKind.Deadline, capture.kind)
    assertEquals("Made up essay", capture.title)
    assertEquals(day(4), capture.date)
    assertEquals("Added Made up essay to To do, due Fri, Nov 6", capture.confirmation)
  }

  @Test
  fun by_a_date_makes_a_deadline_with_its_time() {
    val capture = read("send the made up form by 11/14 at 5pm")

    assertEquals(ItemKind.Deadline, capture.kind)
    assertEquals("Send the made up form", capture.title)
    assertEquals("Added Send the made up form to To do, due Sat, Nov 14 at 5:00 PM", capture.confirmation)
  }

  @Test
  fun due_with_no_date_is_just_a_word() {
    val capture = read("check what is due")

    assertEquals(ItemKind.Task, capture.kind)
    assertEquals("Check what is due", capture.title)
  }

  @Test
  fun an_exam_with_a_date_is_an_exam() {
    val capture = read("made up biology midterm next friday at 10am")

    assertEquals(ItemKind.Exam, capture.kind)
    assertEquals("Made up biology midterm", capture.title)
    assertEquals(day(4), capture.date)
    assertEquals(time(10), capture.time)
  }

  @Test
  fun an_exam_with_no_date_is_a_task() {
    assertEquals(ItemKind.Task, read("study for the made up exam").kind)
  }

  // Long text

  @Test
  fun a_long_capture_is_cut_to_its_first_sentence_and_kept_whole() {
    val text =
      "Call the made up insurance office tomorrow about the dented bumper. They said to have the claim number ready and to ask for the person who handled it last time, since she knows the history."

    val capture = read(text)

    assertEquals("Call the made up insurance office about the dented bumper.", capture.title)
    assertEquals(text, capture.body)
    assertEquals(day(1), capture.date)
  }

  @Test
  fun a_short_capture_has_no_body() {
    assertNull(read("buy stamps").body)
  }

  @Test
  fun if_only_a_date_was_typed_it_becomes_the_title() {
    val capture = read("tomorrow")

    assertEquals("Tomorrow", capture.title)
    assertEquals(day(1), capture.date)
  }

  @Test
  fun the_confirmation_uses_the_pc_wording() {
    assertEquals("Added Call the made up bank to To do, with no date", CaptureWords.added(ItemKind.Task, "Call the made up bank", null, null, null))
    assertEquals(
      "Added Dentist to To do, for Thu, Nov 12 at 3:00 PM",
      CaptureWords.added(ItemKind.Reminder, "Dentist", LocalDate(2026, 11, 12), time(15), null),
    )
    assertEquals("Added Paper to To do, due Fri, Nov 13", CaptureWords.added(ItemKind.Deadline, "Paper", LocalDate(2026, 11, 13), null, null))
    assertEquals("Added Stretch to To do, every day", CaptureWords.added(ItemKind.Reminder, "Stretch", null, null, Recurrence(RecurrenceUnit.Day)))
    assertEquals("Added Stretch to To do, every day, at 8:00 AM", CaptureWords.added(ItemKind.Reminder, "Stretch", null, time(8), Recurrence(RecurrenceUnit.Day)))
  }

  @Test
  fun nothing_it_says_has_an_em_dash() {
    val samples = listOf("call mom at 4", "made up essay due friday", "stretch daily at 8", "keep reminding me to stretch")
    val emDash = 0x2014.toChar()
    assertTrue(samples.map { read(it).confirmation }.none { it.contains(emDash) })
  }
}
