package io.github.dl4p1n.waypoint.core.budget

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

/** One work shift on a date, as the PC's WorkShift (only its times matter to pay). */
data class WorkShift(val date: LocalDate, val start: LocalTime, val end: LocalTime)

/**
 * Estimates each paycheck from the work shifts in its pay period and the hourly rate, ported from the PC's
 * PayEstimate. About 14% of gross pay is assumed to be withheld, which is a rough guess, not a tax calculation.
 */
object PayEstimate {
  val DEFAULT_RATE: BigDecimal = BigDecimal("20.00")

  /** What's left of gross pay after withholding, as a rough share. */
  val TAKE_HOME_SHARE: BigDecimal = BigDecimal("0.86")

  /** A pay period closes about a week before its payday. */
  const val PERIOD_LAG_DAYS = 7

  private const val LONGEST_GAP_DAYS = 62

  /** Hours in a shift, as the PC's decimal of TimeSpan.TotalHours. One that ends before it starts runs past midnight. */
  fun hours(shift: WorkShift): BigDecimal {
    var length = Duration.between(shift.start, shift.end)
    if (length.isNegative) length = length.plusDays(1)
    val ticks = length.seconds * 10_000_000L + length.nano / 100
    return BudgetText.decOf(ticks.toDouble() / 36_000_000_000.0)
  }

  /** Take-home pay for these hours, in cents, or null with no hours to go on. */
  fun cents(hours: BigDecimal, rate: BigDecimal): Long? {
    if (hours.signum() <= 0 || rate.signum() <= 0) return null
    val gross = BudgetText.multiply(BudgetText.multiply(BudgetText.multiply(hours, rate), TAKE_HOME_SHARE), BigDecimal(100))
    return gross.setScale(0, RoundingMode.HALF_UP).toLong()
  }

  /** The work days a payday pays for. Null if there's no earlier payday to measure from. */
  fun period(pay: ScheduledItem, payday: LocalDate): Pair<LocalDate, LocalDate>? {
    var day = payday.minusDays(1)
    val earliest = payday.minusDays(LONGEST_GAP_DAYS.toLong())
    while (day >= earliest) {
      if (BudgetMath.falls(pay, day)) return day.plusDays((1 - PERIOD_LAG_DAYS).toLong()) to payday.minusDays(PERIOD_LAG_DAYS.toLong())
      day = day.minusDays(1)
    }
    return null
  }

  private fun hoursIn(period: Pair<LocalDate, LocalDate>, shiftsOn: (LocalDate) -> List<WorkShift>): BigDecimal {
    var hours = BigDecimal.ZERO
    var day = period.first
    while (day <= period.second) {
      for (shift in shiftsOn(day)) hours = hours.add(hours(shift))
      day = day.plusDays(1)
    }
    return hours
  }

  /** How a payday's estimate was worked out, to check against a pay stub. Null if there's no period or no shifts. */
  fun explain(pay: ScheduledItem, payday: LocalDate, rate: BigDecimal, shiftsOn: (LocalDate) -> List<WorkShift>): String? {
    val period = period(pay, payday) ?: return null
    val hours = hoursIn(period, shiftsOn)
    if (hours.signum() <= 0) return null
    return "It pays for ${BudgetText.short(period.first)} to ${BudgetText.short(period.second)}: ${BudgetText.upToTwoPlaces(hours)} hours on your schedule × " +
      "$${BudgetText.twoPlaces(rate)} × ${BudgetText.percent(TAKE_HOME_SHARE)} take-home, which is a rough guess at withholding. " +
      "If a pay stub says otherwise, the hours or the share are off."
  }

  /** The paycheck with an estimate for each payday in the next [days] days whose period has shifts. */
  fun withEstimates(pay: ScheduledItem, today: LocalDate, days: Int, rate: BigDecimal, shiftsOn: (LocalDate) -> List<WorkShift>): ScheduledItem {
    val amounts = linkedMapOf<LocalDate, Long>()
    for (offset in 0..days) {
      val payday = today.plusDays(offset.toLong())
      if (!BudgetMath.falls(pay, payday)) continue
      val period = period(pay, payday) ?: continue
      cents(hoursIn(period, shiftsOn), rate)?.let { amounts[payday] = it }
    }
    return if (amounts.isNotEmpty()) pay.copy(amounts = amounts) else pay
  }
}
