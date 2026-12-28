package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** One work shift on a date, as the PC's WorkShift (only its times matter to pay). */
data class WorkShift(
  val date: LocalDate,
  val start: LocalTime,
  val end: LocalTime,
  /** The calendar it was read from, for how an estimate was worked out, or null for typed hours. */
  val calendar: String? = null,
)

/**
 * Estimates each paycheck from the work shifts in its pay period and the hourly rate, ported from the PC's
 * PayEstimate. What's taken home and when a pay period closes are the person's to set ([MoneyNumbers]).
 */
object PayEstimate {
  private const val LONGEST_GAP_DAYS = 62

  private const val NANOS_PER_DAY = 86_400_000_000_000L

  /** Hours in a shift, as the PC's decimal of TimeSpan.TotalHours. One that ends before it starts runs past midnight. */
  fun hours(shift: WorkShift): Decimal {
    var nanos = shift.end.toNanosecondOfDay() - shift.start.toNanosecondOfDay()
    if (nanos < 0) nanos += NANOS_PER_DAY
    val ticks = nanos / 100
    return BudgetText.decOf(ticks.toDouble() / 36_000_000_000.0)
  }

  /** Take-home pay for these hours, in cents, or null with no hours to go on. */
  fun cents(hours: Decimal, rate: Decimal, numbers: MoneyNumbers): Long? {
    if (hours.signum() <= 0 || rate.signum() <= 0) return null
    val gross = BudgetText.multiply(BudgetText.multiply(BudgetText.multiply(hours, rate), numbers.takeHomeShare), Decimal.of(100))
    return gross.setScale(0, RoundingMode.HALF_UP).toLong()
  }

  /**
   * The work days a payday pays for. Null if there's no earlier payday to measure from. A payday that came early for a
   * weekend or a holiday is measured from the day it's set for, since the period closed when it always does.
   */
  fun period(pay: ScheduledItem, payday: LocalDate, numbers: MoneyNumbers): Pair<LocalDate, LocalDate>? {
    var day = payday.minusDays(1)
    val earliest = payday.minusDays(LONGEST_GAP_DAYS.toLong())
    while (day >= earliest) {
      if (BudgetMath.falls(pay, day)) return BudgetMath.setFor(pay, day).plusDays((1 - numbers.payLagDays).toLong()) to BudgetMath.setFor(pay, payday).minusDays(numbers.payLagDays.toLong())
      day = day.minusDays(1)
    }
    return null
  }

  private fun shiftsIn(period: Pair<LocalDate, LocalDate>, shiftsOn: (LocalDate) -> List<WorkShift>): List<WorkShift> =
    generateSequence(period.first) { it.plusDays(1) }.takeWhile { it <= period.second }.flatMap { shiftsOn(it) }.toList()

  private fun hoursIn(shifts: List<WorkShift>): Decimal = shifts.fold(Decimal.ZERO) { hours, shift -> hours.add(hours(shift)) }

  /** How a payday's estimate was worked out, to check against a pay stub. Null if there's no period or no shifts. */
  fun explain(pay: ScheduledItem, payday: LocalDate, rate: Decimal, numbers: MoneyNumbers, shiftsOn: (LocalDate) -> List<WorkShift>): String? {
    val period = period(pay, payday, numbers) ?: return null
    val shifts = shiftsIn(period, shiftsOn)
    val hours = hoursIn(shifts)
    if (hours.signum() <= 0) return null
    val fromCalendar = shifts.filter { it.calendar != null }
    val calendars = fromCalendar.mapNotNull { it.calendar }.distinct()
    val from =
      if (calendars.isEmpty()) ""
      else " (${BudgetText.upToTwoPlaces(hoursIn(fromCalendar))} of them from shifts in the ${if (calendars.size == 1) "calendar" else "calendars"} ${calendars.joinToString(" and ")})"
    val share = if (numbers.takeHomePercent == MoneyNumbers.USUAL.takeHomePercent) "which is a rough guess at withholding" else "the share set under Work hours in Settings"
    return "It pays for ${BudgetText.short(period.first)} to ${BudgetText.short(period.second)}: ${BudgetText.upToTwoPlaces(hours)} hours on your schedule$from × " +
      "$${BudgetText.twoPlaces(rate)} × ${numbers.takeHomeText} take-home, $share. " +
      "If a pay stub says otherwise, the hours or the share are off."
  }

  /** The paycheck with an estimate for each payday in the next [days] days whose period has shifts. */
  fun withEstimates(pay: ScheduledItem, today: LocalDate, days: Int, rate: Decimal, numbers: MoneyNumbers, shiftsOn: (LocalDate) -> List<WorkShift>): ScheduledItem {
    val amounts = linkedMapOf<LocalDate, Long>()
    for (offset in 0..days) {
      val payday = today.plusDays(offset.toLong())
      if (!BudgetMath.falls(pay, payday)) continue
      val period = period(pay, payday, numbers) ?: continue
      cents(hoursIn(shiftsIn(period, shiftsOn)), rate, numbers)?.let { amounts[payday] = it }
    }
    return if (amounts.isNotEmpty()) pay.copy(amounts = amounts) else pay
  }
}
