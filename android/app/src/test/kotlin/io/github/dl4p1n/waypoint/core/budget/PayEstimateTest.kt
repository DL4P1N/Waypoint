package io.github.dl4p1n.waypoint.core.budget

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports the pure PayEstimate cases of the PC's PayEstimateTests.cs. */
class PayEstimateTest {
  // A Monday. Paydays are the 10th and 25th, earlier on a weekend, so Nov 10 and Nov 25.
  private val today = LocalDate.of(2026, 11, 2)
  private val paycheck = ScheduledItem("Paycheck", 85000, listOf(10, 25), true)
  private val twenty = BigDecimal("20.00")

  /** Mondays and Wednesdays, 9 to 5. */
  private fun mondaysAndWednesdays(day: LocalDate): List<WorkShift> =
    if (day.dayOfWeek == DayOfWeek.MONDAY || day.dayOfWeek == DayOfWeek.WEDNESDAY) listOf(WorkShift(day, LocalTime.of(9, 0), LocalTime.of(17, 0))) else emptyList()

  private fun assertDecimal(expected: String, actual: BigDecimal) = assertEquals(0, BigDecimal(expected).compareTo(actual))

  @Test
  fun a_shift_past_midnight_still_counts_its_hours() {
    assertDecimal("8", PayEstimate.hours(WorkShift(today, LocalTime.of(9, 0), LocalTime.of(17, 0))))
    assertDecimal("6.5", PayEstimate.hours(WorkShift(today, LocalTime.of(20, 0), LocalTime.of(2, 30))))
  }

  @Test
  fun take_home_pay_is_hours_times_the_rate_times_the_share() {
    // 40 hours at $20.00 is $800.00 before withholding, and 86% of that is $688.00.
    assertEquals(68800L, PayEstimate.cents(BigDecimal(40), twenty))
    assertEquals(21500L, PayEstimate.cents(BigDecimal("12.5"), PayEstimate.DEFAULT_RATE))
    assertNull(PayEstimate.cents(BigDecimal.ZERO, PayEstimate.DEFAULT_RATE))
  }

  @Test
  fun a_higher_rate_raises_the_estimate_and_a_zero_rate_gives_none() {
    assertEquals(75680L, PayEstimate.cents(BigDecimal(40), BigDecimal(22)))
    assertNull(PayEstimate.cents(BigDecimal(40), BigDecimal.ZERO))
  }

  @Test
  fun an_estimate_says_how_it_was_worked_out() {
    val how = PayEstimate.explain(paycheck, LocalDate.of(2026, 11, 25), twenty, ::mondaysAndWednesdays)

    // Nov 4 to Nov 18 holds five Mondays and Wednesdays of 8 hours.
    assertEquals(
      "It pays for Nov 4 to Nov 18: 40 hours on your schedule × $20.00 × 86% take-home, which is a rough guess at withholding. If a pay stub says otherwise, the hours or the share are off.",
      how,
    )
    assertNull(PayEstimate.explain(paycheck, LocalDate.of(2026, 11, 25), twenty) { emptyList() })
  }

  @Test
  fun a_pay_period_closes_a_week_before_payday_and_starts_after_the_last_one_closed() {
    assertEquals(LocalDate.of(2026, 11, 4) to LocalDate.of(2026, 11, 18), PayEstimate.period(paycheck, LocalDate.of(2026, 11, 25)))
    assertNull(PayEstimate.period(paycheck.copy(pattern = PayPattern.Once, anchor = today), today))
  }

  @Test
  fun each_payday_is_estimated_from_the_shifts_in_its_period() {
    // Nov 4 to Nov 18 has two Mondays and three Wednesdays, so 40 hours, and $20.00 times 86% of that.
    val estimated = PayEstimate.withEstimates(paycheck, today, BudgetMath.FORECAST_DAYS, twenty, ::mondaysAndWednesdays)

    assertEquals(68800L, estimated.amountOn(LocalDate.of(2026, 11, 25)))
    assertEquals(85000L, estimated.amountOn(LocalDate.of(2026, 11, 24)))
  }

  @Test
  fun a_period_with_no_shifts_keeps_the_flat_amount() {
    val estimated = PayEstimate.withEstimates(paycheck, today, BudgetMath.FORECAST_DAYS, twenty) { emptyList() }

    assertNull(estimated.amounts)
    assertEquals(85000L, estimated.amountOn(LocalDate.of(2026, 11, 25)))
  }

  @Test
  fun the_rate_changes_the_estimate_and_a_day_off_lowers_that_paycheck() {
    val rate = PayEstimate.withEstimates(paycheck, today, BudgetMath.FORECAST_DAYS, BigDecimal(22), ::mondaysAndWednesdays)
    assertEquals(75680L, rate.amountOn(LocalDate.of(2026, 11, 25)))

    // 32 hours instead of 40.
    val dayOff = PayEstimate.withEstimates(paycheck, today, BudgetMath.FORECAST_DAYS, twenty) { day ->
      if (day == LocalDate.of(2026, 11, 11)) emptyList() else mondaysAndWednesdays(day)
    }
    assertEquals(55040L, dayOff.amountOn(LocalDate.of(2026, 11, 25)))
  }

  @Test
  fun the_estimate_only_covers_the_paydays_in_the_window() {
    val estimated = PayEstimate.withEstimates(paycheck, today, BudgetMath.FORECAST_DAYS, twenty, ::mondaysAndWednesdays)

    assertTrue(estimated.amounts!!.keys.all { it >= today && it <= today.plusDays(BudgetMath.FORECAST_DAYS.toLong()) })
    assertTrue(estimated.amounts!!.containsKey(LocalDate.of(2026, 11, 10)))
  }
}
