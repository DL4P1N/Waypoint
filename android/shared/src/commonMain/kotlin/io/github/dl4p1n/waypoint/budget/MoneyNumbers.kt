package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal

/** Which of the money numbers a box in Settings changes, and the preference it's kept under, which the PC shares. */
enum class MoneyNumber(val key: String) {
  TakeHome("take_home_percent"),
  PayLag("pay_lag_days"),
  CheckingMinimum("checking_minimum_cents"),
  CushionTarget("cushion_target_cents"),
}

/** What typing a number came to: what to save, or null when it can't be used, and what to say either way. */
data class TypedNumber(val value: String?, val text: String)

/**
 * The money numbers a person can set, with what's used until they do, as the PC's MoneyNumbers
 * (shared/budget/money-numbers-vectors.json holds both to it). Two estimate paychecks: [takeHomePercent], the share of
 * gross pay that's taken home (plain digits, "86" or "84.5"), and [payLagDays], the days from the end of a pay period
 * to its payday. Two judge balances: the least to keep in checking, and what the cushion should reach. One that's
 * missing, blank or out of range counts as not set. The usual 86% is a rough guess at withholding, not a tax
 * calculation, and a pay stub is the way to check it.
 */
data class MoneyNumbers(
  val takeHomePercent: String = "86",
  val payLagDays: Int = 7,
  val checkingMinimumCents: Long = 15000,
  val cushionTargetCents: Long = 50000,
) {
  /** [takeHomePercent] as a share of 1. */
  val takeHomeShare: Decimal
    get() = Decimal.parse(takeHomePercent).movePointLeft(2)

  /** The take-home share as it's said: 86% or 84.5%. */
  val takeHomeText: String
    get() = "$takeHomePercent%"

  /** Where the cushion holds more than it needs: a fifth past its target, so one just past it isn't called spare yet. */
  val cushionTopCents: Long
    get() = cushionTargetCents + cushionTargetCents / 5

  /** A number as its box shows it: 86, 7 or 150.00. */
  fun box(which: MoneyNumber): String = when (which) {
    MoneyNumber.TakeHome -> takeHomePercent
    MoneyNumber.PayLag -> payLagDays.toString()
    MoneyNumber.CheckingMinimum -> Decimal.of(checkingMinimumCents, 2).toPlainString()
    MoneyNumber.CushionTarget -> Decimal.of(cushionTargetCents, 2).toPlainString()
  }

  private fun said(which: MoneyNumber, how: String): String = when (which) {
    MoneyNumber.TakeHome -> "Take-home share is $how $takeHomeText, for estimating paychecks from your shifts."
    MoneyNumber.PayLag ->
      if (payLagDays == 0) "Payday is $how the day a pay period ends." else "Payday is $how $payLagDays ${if (payLagDays == 1) "day" else "days"} after a pay period ends."
    MoneyNumber.CheckingMinimum -> "Checking minimum is $how ${BudgetText.money(checkingMinimumCents)}."
    MoneyNumber.CushionTarget -> if (cushionTargetCents == 0L) "There's no cushion target now." else "Cushion target is $how ${BudgetText.money(cushionTargetCents)}."
  }

  companion object {
    val USUAL = MoneyNumbers()

    const val TAKE_HOME_LABEL = "Take-home share of your pay, in percent"
    const val TAKE_HOME_NOTE = "What's left after taxes. On a pay stub, it's take-home pay divided by gross pay."
    const val PAY_LAG_LABEL = "Days from the end of a pay period to payday"
    const val BALANCES_TITLE = "Checking minimum and cushion"
    const val CHECKING_MINIMUM_LABEL = "Checking minimum, the least you want in checking"
    const val CUSHION_TARGET_LABEL = "Cushion target, what you want your cushion to reach"
    const val CUSHION_TARGET_NOTE = "Money more than a fifth past the target shows as ready to invest. With 0, there's no target."

    private const val MAX_LAG_DAYS = 31L
    private const val MAX_CENTS = 100_000_000L

    private val PERCENT = Regex("[0-9]{1,3}(\\.[0-9]{1,2})?")
    private val WHOLE = Regex("[0-9]{1,9}")

    /** The numbers in use, from what's saved under each key. */
    fun read(saved: (String) -> String?): MoneyNumbers = MoneyNumbers(
      percent(saved(MoneyNumber.TakeHome.key)) ?: USUAL.takeHomePercent,
      whole(saved(MoneyNumber.PayLag.key), MAX_LAG_DAYS)?.toInt() ?: USUAL.payLagDays,
      whole(saved(MoneyNumber.CheckingMinimum.key), MAX_CENTS) ?: USUAL.checkingMinimumCents,
      whole(saved(MoneyNumber.CushionTarget.key), MAX_CENTS) ?: USUAL.cushionTargetCents,
    )

    /** What was typed in a number's box. An emptied box goes back to the usual number, saved as a blank. */
    fun typed(which: MoneyNumber, text: String): TypedNumber {
      val typed = text.trim()
      if (typed.isEmpty()) return TypedNumber("", USUAL.said(which, "back to"))
      fun saved(value: String) = TypedNumber(value, read { key -> value.takeIf { key == which.key } }.said(which, "now"))
      return when (which) {
        MoneyNumber.TakeHome -> {
          val percent = percent(typed.trimEnd('%').trimEnd().replace(',', '.'))
          when {
            percent == null -> TypedNumber(null, "Take-home share has to be above 0% and at most 100%, like 86.")
            // Someone who thinks of it as a share types 0.86, which as a percent would be next to nothing.
            Decimal.parse(percent) < Decimal.of(1) -> TypedNumber(null, "Type it as a percent, like 86.")
            else -> saved(percent)
          }
        }
        MoneyNumber.PayLag ->
          whole(typed, MAX_LAG_DAYS)?.let { saved(it.toString()) }
            ?: TypedNumber(null, "It has to be a whole number of days from 0 to $MAX_LAG_DAYS, like ${USUAL.payLagDays}.")
        MoneyNumber.CheckingMinimum, MoneyNumber.CushionTarget -> {
          val name = if (which == MoneyNumber.CheckingMinimum) "Checking minimum" else "Cushion target"
          val cents = TypedMoney.cents(typed)
          when {
            typed.replace("$", "").trimStart().startsWith("-") -> TypedNumber(null, "$name can't be below ${BudgetText.money(0)}.")
            cents == null -> TypedNumber(null, TypedMoney.problem(typed, "Try an amount like ${USUAL.box(which)}."))
            cents > MAX_CENTS -> TypedNumber(null, "$name can be at most ${BudgetText.money(MAX_CENTS)}.")
            else -> saved(cents.toString())
          }
        }
      }
    }

    /** Above 0 and up to 100, with at most two decimals, without the zeros it doesn't need. */
    private fun percent(text: String?): String? {
      if (text == null || !PERCENT.matches(text)) return null
      val number = Decimal.parse(text)
      return if (number.signum() > 0 && number <= Decimal.of(100)) number.stripTrailingZeros().toPlainString() else null
    }

    private fun whole(text: String?, most: Long): Long? = text?.takeIf { WHOLE.matches(it) }?.toLong()?.takeIf { it <= most }
  }
}
