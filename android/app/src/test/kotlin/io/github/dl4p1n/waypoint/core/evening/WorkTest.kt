package io.github.dl4p1n.waypoint.core.evening

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Work hours as the PC reads, keeps and says them. Made-up hours and pay. Dec 7 2026 is a Monday. */
class WorkTest {
  private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

  @Test
  fun a_range_in_the_first_box_reads_as_work_hours() {
    assertEquals(t(9) to t(17), Work.readHours("9-5", ""))
    assertEquals(t(9) to t(17), Work.readHours("9am-5pm", ""))
    assertEquals(t(13) to t(17), Work.readHours("1-5pm", ""))
    assertEquals(t(9) to t(17), Work.readHours("9-5pm", ""))
    assertEquals(t(10, 30) to t(14), Work.readHours("10:30 to 2", ""))
    assertEquals(t(13) to t(17), Work.readHours("13:00-17:00", ""))
    assertEquals(t(22) to t(6), Work.readHours("10pm-6am", ""))
  }

  @Test
  fun two_boxes_take_the_pc_time_forms() {
    assertEquals(t(9) to t(17), Work.readHours("9:00 AM", "5:00 PM"))
    assertEquals(t(9) to t(17, 30), Work.readHours("9am", "5:30pm"))
    assertEquals(t(21, 30) to t(23), Work.readHours("21:30", "11 PM"))
    assertNull(Work.readHours("nine", "five"))
    assertNull(Work.readHours("9", "5"))
    assertNull(Work.readHours("5-5", ""))
    // Without AM or PM, an end that would come first is in the evening, as on the PC.
    assertEquals(t(9) to t(21), Work.readHours("9-9", ""))
  }

  @Test
  fun a_dated_entry_takes_the_place_of_the_days_regular_hours() {
    val weekly = listOf(WeeklyHours(DayOfWeek.MONDAY, t(9), t(17)), WeeklyHours(DayOfWeek.TUESDAY, t(12), t(16)))
    val monday = LocalDate.of(2026, 12, 7)
    val dates = listOf(WorkDate(monday, t(7), t(11)), WorkDate(monday.plusDays(1), null, null))

    assertEquals(listOf(WorkShift(monday, t(7), t(11), 0)), Work.shiftsOn(monday, weekly, dates, 0))
    assertEquals(emptyList<WorkShift>(), Work.shiftsOn(monday.plusDays(1), weekly, dates, 0))
    assertEquals(listOf(WorkShift(monday.plusDays(7), t(9), t(17), 15)), Work.shiftsOn(monday.plusDays(7), weekly, dates, 15))
  }

  @Test
  fun working_from_home_has_nothing_to_leave_for() {
    val shift = WorkShift(LocalDate.of(2026, 12, 7), t(9), t(17), 0)
    assertTrue(shift.isRemote)
    assertEquals(shift.starts, shift.leaveAt)
    assertFalse(WorkShift(LocalDate.of(2026, 12, 7), t(9), t(17)).isRemote)
  }

  @Test
  fun replies_are_the_pcs_words() {
    val monday = LocalDate.of(2026, 12, 7)
    assertEquals("Work saved: Monday, Wednesday, 9:00 AM to 5:00 PM.", Work.weeklySaved(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), t(9), t(17)))
    assertEquals("Off your regular hours: Monday.", Work.weeklyRemoved(listOf(DayOfWeek.MONDAY)))
    assertEquals("Work saved: Monday, Dec 7, 7:00 AM to 11:00 AM.", Work.shiftSaved(monday, t(7), t(11)))
    assertEquals("Off work Monday, Dec 7.", Work.dayOffSaved(monday))
    assertEquals("Monday, Dec 7 is back to the usual hours.", Work.dateRemoved(monday))
    assertEquals("Mon, Dec 7  off", Work.dateRow(WorkDate(monday, null, null)))
    assertEquals("Monday  9:00 AM to 5:00 PM", Work.weeklyRow(WeeklyHours(DayOfWeek.MONDAY, t(9), t(17))))
    assertEquals("Hourly rate is now $1,234.50. Paychecks are estimated from your shifts at that rate.", Work.rateSaved(123_450))
  }

  @Test
  fun pay_is_read_and_kept_as_the_pc_does() {
    assertEquals(2_000L, Work.parseCents("$20"))
    assertEquals(2_250L, Work.parseCents("22.5"))
    assertEquals(100_000L, Work.parseCents("1,000.00"))
    assertNull(Work.parseCents("twenty"))
    assertNull(Work.parseCents("-3"))
    assertTrue(Work.rateProblem(0))
    assertTrue(Work.rateProblem(100_001))
    assertFalse(Work.rateProblem(100_000))
    assertEquals("22.5", Work.storeRate(2_250))
    assertEquals("20", Work.storeRate(2_000))
    assertEquals(2_250L, Work.readRate("22.50"))
    assertNull(Work.readRate("0"))
    assertEquals("22.50", Work.rateText(2_250))
  }

  @Test
  fun the_week_lists_monday_first() {
    val sunday = WeeklyHours(DayOfWeek.SUNDAY, t(10), t(14))
    val monday = WeeklyHours(DayOfWeek.MONDAY, t(9), t(17))
    assertEquals(listOf(monday, sunday), Work.ordered(listOf(sunday, monday)))
    assertEquals(DayOfWeek.FRIDAY, Work.readDay("Friday"))
    assertNull(Work.readDay("Fri"))
  }
}
