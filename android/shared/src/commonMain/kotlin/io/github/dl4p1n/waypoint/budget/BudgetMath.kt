package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.math.abs
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.isoDayNumber

/** The budget's arithmetic, ported from the PC's BudgetMath. */
object BudgetMath {
  const val DEFAULT_CATEGORY = "Buffer"

  /** Stored for a purchase left uncategorized on purpose. Never a category itself. */
  const val UNCATEGORIZED = ""

  /** What an uncategorized purchase is listed under. */
  const val UNCATEGORIZED_LABEL = "Uncategorized"
  const val WAIT_HOURS = 48

  /** A year. No wait is longer. */
  const val MAX_WAIT_HOURS = 8760
  const val WAIT_TOO_LONG = "It can wait up to 8760 hours, which is a year."
  const val WAIT_MATCH_DAYS = 30
  const val PAY_MATCH_DAYS = 3
  const val TYPED_PAY_RATIO = 2

  /** A real deposit as small as this share of a typed paycheck, a quarter, is still that paycheck. */
  const val TYPED_PAY_FLOOR = 4

  /**
   * A deposit near a payday that isn't close to the amount expected still counts as that paycheck from half of it to
   * double it. Less than half could be a refund, and more than double isn't a paycheck that came in short or long.
   */
  const val PLAUSIBLE_PAY_RATIO = 2
  const val FORECAST_DAYS = 35
  val PAY_MATCH_SHARE: Decimal = Decimal.parse("0.2")
  val FREELANCE_TAX_SHARE: Decimal = Decimal.parse("0.25")

  private const val LONGEST_MOVE = 4
  private const val LOOK_AHEAD_DAYS = 400

  /** What a typed paycheck's checking row is called: the label, and the moment it was typed as local wall time when that's known. */
  fun typedPay(label: String, at: LocalDateTime?): String = if (at == null) "$label (typed)" else "$label (typed ${wallMoment(at)})"

  /** When a typed paycheck's row says it was typed, or null when it doesn't say. */
  fun typedPayAt(description: String): LocalDateTime? {
    val start = description.lastIndexOf("(typed ")
    if (start < 0 || !description.endsWith(")")) return null
    val text = description.substring(start + 7, description.length - 1)
    return if (typedMoment.matches(text)) runCatching { LocalDateTime.parse(text) }.getOrNull() else null
  }

  private val typedMoment = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}""")

  /**
   * A monthly cap as a weekly one (twelve months over 52 weeks), rounded up to a whole dollar. Worked out in whole
   * cents, so a cap whose week is already a whole dollar, such as $286.00 a month, stays there ($66.00).
   */
  fun weeklyCap(monthlyCents: Long): Long = (monthlyCents * 12 + 5199).floorDiv(5200) * 100

  fun weekStart(day: LocalDate): LocalDate = day.minusDays((day.dayOfWeek.isoDayNumber - 1).toLong())

  /** The next date this day of the month comes around, today included. */
  fun nextMonthDay(today: LocalDate, day: Int): LocalDate {
    var date = onDay(today.year, today.monthValue, day)
    if (date < today) {
      val next = today.plusMonths(1)
      date = onDay(next.year, next.monthValue, day)
    }
    return date
  }

  /** What to pay so the balance lands at this share of the limit. Zero if it's already there. */
  fun payDownTo(balanceCents: Long, limitCents: Long, share: Decimal): Long =
    maxOf(balanceCents - BudgetText.multiply(BudgetText.dec(limitCents), share).setScale(0, RoundingMode.DOWN).toLong(), 0)

  /** The next date a scheduled item lands, today included, skipping any that already arrived. Null if it's done. */
  fun nextOccurrence(item: ScheduledItem, today: LocalDate, received: List<PayDeposit>? = null): LocalDate? {
    var day = today
    val last = today.plusDays(LOOK_AHEAD_DAYS.toLong())
    while (day <= last) {
      if (falls(item, day) && !arrived(item, day, received)) return day
      day = day.plusDays(1)
    }
    return null
  }

  /**
   * What's still to come out today, then what's expected after today, in date order. Anything already received is
   * left out, so it can't count twice. A bill that fell due and that no bank has shown paid ([ScheduledItem.owed])
   * comes out today, and so does a card's autopay in the same state ([BudgetAccount.autopayOwedOn]). A bill charged
   * to a card doesn't touch checking itself. It's added to the autopay for the statement it lands on: the first
   * autopay still to come also takes what the card owes now, and each one after it takes the bills charged since. A
   * card with no autopay day has no day its bills reach checking, so each counts against checking the day it's due.
   */
  fun flows(today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): List<CashFlow> {
    val flows = mutableListOf<CashFlow>()
    val last = today.plusDays(days.toLong())

    // Each card's autopays from the first still to come, with what's charged to each. The card's own balance goes
    // with the first, and a credit left over (the bank owes money) carries to the next.
    class Autopay(val card: BudgetAccount, val dates: List<LocalDate>, val charged: LongArray)
    val autopays = cards.filter { it.autopayDay != null }.map { card ->
      val dates = mutableListOf(card.autopayOwedOn ?: nextMonthDay(today.plusDays(1), card.autopayDay!!))
      while (dates.last() <= last) dates += nextMonthDay(dates.last().plusDays(1), card.autopayDay!!)
      Autopay(card, dates, LongArray(dates.size))
    }

    fun charge(card: BudgetAccount, day: LocalDate, cents: Long) {
      val autopay = autopays.first { it.card === card }
      val index = autopay.dates.indexOfFirst { statementCutoff(card, it) >= day }
      if (index >= 0) autopay.charged[index] += cents
    }

    for (item in items.filter { !it.owed.isNullOrEmpty() }) {
      for (due in item.owed!!.sorted()) {
        val card = chargedTo(item, cards)
        if (card == null || card.autopayDay == null) {
          flows += CashFlow(today, item.label, item.amountOn(due), once = item.pattern == PayPattern.Once, dueOn = due)
        } else {
          charge(card, due, -item.amountOn(due))
        }
      }
    }

    val carried = LongArray(autopays.size) { autopays[it].card.balanceCents }
    fun pay(index: Int, number: Int, day: LocalDate, due: LocalDate? = null) {
      // A card the bank owes money on (a refund left a credit) has nothing to take, and never pays checking.
      val autopay = autopays[index]
      val owed = carried[index] + autopay.charged[number]
      if (owed > 0) flows += CashFlow(day, "${autopay.card.name} autopay", -owed, true, dueOn = due)
      carried[index] = minOf(owed, 0)
    }

    autopays.forEachIndexed { index, autopay -> autopay.card.autopayOwedOn?.let { pay(index, 0, today, it) } }

    for (offset in 1..days) {
      val day = today.plusDays(offset.toLong())
      for (item in items.filter { falls(it, day) && !arrived(it, day, received) }) {
        val card = chargedTo(item, cards)
        if (card == null || card.autopayDay == null) {
          flows += CashFlow(day, item.label, item.amountOn(day), once = item.pattern == PayPattern.Once)
        } else {
          charge(card, day, -item.amountOn(day))
        }
      }

      autopays.forEachIndexed { index, autopay ->
        val number = autopay.dates.indexOf(day)
        if (number >= 0) pay(index, number, day)
      }
    }
    return flows
  }

  /** The card a bill is charged to, or null when it comes out of checking or its card is gone. */
  private fun chargedTo(item: ScheduledItem, cards: List<BudgetAccount>): BudgetAccount? =
    item.account?.let { name -> cards.firstOrNull { it.name.equals(name, ignoreCase = true) } }

  /**
   * The last day a charge still makes a card's autopay: the statement close before it, or the day before the autopay
   * when the close day isn't known.
   */
  private fun statementCutoff(card: BudgetAccount, autopay: LocalDate): LocalDate {
    val closeDay = card.closeDay ?: return autopay.minusDays(1)
    var close = onDay(autopay.year, autopay.monthValue, closeDay)
    if (close >= autopay) {
      val before = autopay.minusMonths(1)
      close = onDay(before.year, before.monthValue, closeDay)
    }
    return close
  }

  /**
   * The autopay that takes a charge made on a day: the first one still to come whose statement the day lands on. Null
   * for a card with no autopay day. Without a day it's the first autopay still to come.
   */
  fun autopayFor(card: BudgetAccount, today: LocalDate, day: LocalDate? = null): LocalDate? {
    val autopayDay = card.autopayDay ?: return null
    var autopay = card.autopayOwedOn ?: nextMonthDay(today.plusDays(1), autopayDay)
    while (day != null && statementCutoff(card, autopay) < day) autopay = nextMonthDay(autopay.plusDays(1), autopayDay)
    return autopay
  }

  /**
   * The lowest a balance gets from one day through another, and when, given what moves it. Each day counts as it
   * ends, and the first of equal lows is the one named. With nothing moving in that time it's the balance on the first day.
   */
  fun lowest(startCents: Long, flows: List<CashFlow>, from: LocalDate, through: LocalDate): Pair<Long, LocalDate> {
    var balance = startCents + flows.filter { it.date <= from }.sumOf { it.cents }
    var lowest = balance to from
    for ((date, day) in flows.filter { it.date > from && it.date <= through }.groupBy { it.date }.toList().sortedBy { it.first }) {
      balance += day.sumOf { it.cents }
      if (balance < lowest.first) lowest = balance to date
    }
    return lowest
  }

  fun forecast(startCents: Long, today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): ForecastResult {
    val flows = flows(today, days, items, cards, received)
    val end = today.plusDays(days.toLong())
    val (lowest, lowestOn) = lowest(startCents, flows, today, end)
    return ForecastResult(lowest, lowestOn, startCents + flows.sumOf { it.cents }, end)
  }

  /**
   * The lowest the balance gets on a day still to come, and when. Today isn't counted, so a balance that only rises
   * shows the dip that's actually ahead. What's still to come out today is taken off first. Null with nothing ahead.
   */
  fun lowestAhead(startCents: Long, today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): Pair<Long, LocalDate>? {
    val flows = flows(today, days, items, cards, received)
    val first = flows.firstOrNull { it.date > today } ?: return null
    return lowest(startCents, flows, first.date, today.plusDays(days.toLong()))
  }

  /**
   * The bills and low point before the next expected paycheck lands. A one-off deposit before it counts as money in
   * on its day, and isn't the payday.
   */
  fun untilPayday(startCents: Long, today: LocalDate, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): PaydayOutlook {
    val flows = flows(today, FORECAST_DAYS, items, cards, received)
    val payday = flows.firstOrNull { it.cents > 0 && !it.isCard && !it.once }
    val before = flows.filter { payday == null || it.date < payday.date }
    val (lowest, lowestOn) = lowest(startCents, before, today, today.plusDays(FORECAST_DAYS.toLong()))
    return PaydayOutlook(payday, lowest, lowestOn, before.filter { it.cents < 0 })
  }

  /** The expected date a real deposit belongs to, nearest first. Null if it's too far off in date or amount. */
  fun expectedNear(item: ScheduledItem, date: LocalDate, cents: Long?): LocalDate? =
    (-PAY_MATCH_DAYS..PAY_MATCH_DAYS).sortedBy { abs(it) }
      .map { date.plusDays(it.toLong()) }
      .filter { falls(item, it) }
      .firstOrNull { day -> cents == null || near(cents, item.amountCents) || near(cents, item.amountOn(day)) }

  private fun near(amount: Long, expected: Long): Boolean = abs(amount - expected) * 5 <= expected

  /** Whether an amount is close to what a payday was expected to bring: its estimate, or the flat amount. */
  fun nearPay(item: ScheduledItem, day: LocalDate, cents: Long): Boolean = near(cents, item.amountCents) || near(cents, item.amountOn(day))

  /**
   * The expected date a real deposit is plausibly the pay of, when its amount isn't close ([expectedNear]): the
   * nearest payday in the same days that it's at least half of and no more than double ([PLAUSIBLE_PAY_RATIO]). A
   * paycheck that lands early and short is still that paycheck, and counting it as one keeps the forecast from adding
   * the expected one on top. Erring this way can leave a paycheck out for a few days, when some other deposit of that
   * size came first. It never adds money that isn't there.
   */
  fun expectedAbout(item: ScheduledItem, date: LocalDate, cents: Long): LocalDate? =
    (-PAY_MATCH_DAYS..PAY_MATCH_DAYS).sortedBy { abs(it) }
      .map { date.plusDays(it.toLong()) }
      .filter { falls(item, it) }
      .firstOrNull { day -> about(cents, item.amountCents) || about(cents, item.amountOn(day)) }

  private fun about(amount: Long, expected: Long): Boolean = amount * PLAUSIBLE_PAY_RATIO >= expected && amount <= expected * PLAUSIBLE_PAY_RATIO

  /**
   * The days a repeating to-do with an amount comes on, for the forecast: the day it's due now, then each repeat by
   * its own rule, through the days the forecast looks ahead. The repeats count on from the usual date when the to-do
   * was moved, as checking it off does. One that's overdue has its due day and then the repeats from today on: the
   * ones missed in between don't pile up, as they don't on To do.
   */
  fun repeatDates(recurs: Recurrence, due: LocalDate, usual: LocalDate?, today: LocalDate): List<LocalDate> {
    val dates = mutableListOf(due)
    val last = today.plusDays(LOOK_AHEAD_DAYS.toLong())
    val yesterday = today.minusDays(1)
    var next = recurs.next(usual ?: due, if (due > yesterday) due else yesterday)
    while (next <= last) {
      dates += next
      next = recurs.next(next, next)
    }
    return dates
  }

  fun falls(item: ScheduledItem, day: LocalDate): Boolean {
    val dates = item.dates
    if (!dates.isNullOrEmpty() && day >= dates.first() && day <= dates.last()) return day in dates

    return when (item.pattern) {
      PayPattern.Once -> item.anchor == day
      PayPattern.Weekly, PayPattern.Biweekly -> {
        val cycle = if (item.pattern == PayPattern.Weekly) 7L else 14L
        val anchor = item.anchor ?: return false
        (0..LONGEST_MOVE).map { day.plusDays(it.toLong()) }
          // A bill starts on the date it was given as next due. A payday is counted back from its anchor too.
          .any { date -> (date.toEpochDay() - anchor.toEpochDay()).mod(cycle) == 0L && moved(date, item) == day && (!item.isBill || date >= anchor) }
      }
      PayPattern.MonthDays -> {
        val next = day.plusMonths(1)
        item.days.any { target -> moved(onDay(day.year, day.monthValue, target), item) == day || moved(onDay(next.year, next.monthValue, target), item) == day }
      }
    }
  }

  /**
   * The day a payday is set for, before it moved earlier for a weekend or a bank holiday: the 15th for one paid on
   * Friday the 13th. A day from a pay calendar, and one that didn't move, is itself.
   */
  fun setFor(item: ScheduledItem, payday: LocalDate): LocalDate {
    val dates = item.dates
    if (!item.earlierOnWeekend || (!dates.isNullOrEmpty() && payday >= dates.first() && payday <= dates.last())) return payday
    return when (item.pattern) {
      PayPattern.Once -> payday
      PayPattern.Weekly, PayPattern.Biweekly -> {
        val cycle = if (item.pattern == PayPattern.Weekly) 7L else 14L
        val anchor = item.anchor ?: return payday
        (0..LONGEST_MOVE).map { payday.plusDays(it.toLong()) }
          .firstOrNull { date -> (date.toEpochDay() - anchor.toEpochDay()).mod(cycle) == 0L && moved(date, item) == payday } ?: payday
      }
      PayPattern.MonthDays -> {
        val next = payday.plusMonths(1)
        item.days.flatMap { target -> listOf(onDay(payday.year, payday.monthValue, target), onDay(next.year, next.monthValue, target)) }
          .filter { date -> moved(date, item) == payday }.minOrNull() ?: payday
      }
    }
  }

  /**
   * Whether money expected on a day already came, or a transfer due that day was already seen leaving checking.
   * Only income arrives: a bill that shares its name, such as Rent, is still to pay.
   */
  private fun arrived(item: ScheduledItem, day: LocalDate, received: List<PayDeposit>?): Boolean =
    item.sent?.contains(day) == true ||
      (item.amountCents > 0 && received?.any { it.label == item.label && (it.dueOn == day || calendarMoved(item, it, day)) } == true)

  /** A deposit matched before a calendar came in may sit a few days off the calendar's date for it. */
  private fun calendarMoved(item: ScheduledItem, deposit: PayDeposit, day: LocalDate): Boolean {
    val dates = item.dates
    return !dates.isNullOrEmpty() && deposit.dueOn !in dates && abs(deposit.dueOn.toEpochDay() - day.toEpochDay()) <= PAY_MATCH_DAYS
  }

  private fun moved(date: LocalDate, item: ScheduledItem): LocalDate {
    if (!item.earlierOnWeekend) return date
    var day = date
    while (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY || BankHolidays.isHoliday(day)) day = day.minusDays(1)
    return day
  }

  internal fun onDay(year: Int, month: Int, day: Int): LocalDate {
    val first = LocalDate(year, month, 1)
    return first.withDayOfMonth(minOf(day, first.lengthOfMonth()))
  }
}

/** US federal bank holidays, worked out locally. One on a Sunday is observed on Monday, and a Saturday one isn't moved. */
object BankHolidays {
  fun isHoliday(date: LocalDate): Boolean {
    val observedFromSunday = date.dayOfWeek == DayOfWeek.MONDAY && isFixed(date.minusDays(1))
    return (date.dayOfWeek != DayOfWeek.SUNDAY && isFixed(date)) || observedFromSunday || isFloating(date)
  }

  private fun isFixed(date: LocalDate): Boolean = (date.monthValue to date.day) in setOf(1 to 1, 6 to 19, 7 to 4, 11 to 11, 12 to 25)

  private fun isFloating(date: LocalDate): Boolean {
    val week = ((date.day - 1) / 7) + 1
    val isLastWeek = date.day + 7 > date.lengthOfMonth()
    return when {
      date.dayOfWeek == DayOfWeek.MONDAY && date.monthValue == 1 && week == 3 -> true
      date.dayOfWeek == DayOfWeek.MONDAY && date.monthValue == 2 && week == 3 -> true
      date.dayOfWeek == DayOfWeek.MONDAY && date.monthValue == 9 && week == 1 -> true
      date.dayOfWeek == DayOfWeek.MONDAY && date.monthValue == 10 && week == 2 -> true
      date.dayOfWeek == DayOfWeek.THURSDAY && date.monthValue == 11 && week == 4 -> true
      date.dayOfWeek == DayOfWeek.MONDAY && date.monthValue == 5 -> isLastWeek
      else -> false
    }
  }
}
