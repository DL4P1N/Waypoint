package io.github.dl4p1n.waypoint.budget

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
  const val CHECKING_MINIMUM_CENTS = 15000L
  const val CUSHION_FLOOR_CENTS = 50000L
  const val CUSHION_TOP_CENTS = 60000L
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
   * What's expected after today, in date order. Anything already received is left out. A bill charged to a card
   * doesn't touch checking itself: it's added to that card's next autopay when it lands on the statement the
   * autopay pays, and later ones wait for a statement that hasn't happened yet. A card with no autopay day has no
   * day its bills reach checking, so each counts against checking the day it's due.
   */
  fun flows(today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): List<CashFlow> {
    val flows = mutableListOf<CashFlow>()
    val unpaid = cards.filter { it.autopayDay != null }.toMutableList()
    val charged = mutableMapOf<String, Long>()
    fun chargedOn(name: String): Long = charged.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value ?: 0L
    fun setCharged(name: String, cents: Long) {
      val key = charged.keys.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
      charged[key] = cents
    }

    for (offset in 1..days) {
      val day = today.plusDays(offset.toLong())
      for (item in items.filter { falls(it, day) && !arrived(it, day, received) }) {
        val card = chargedTo(item, cards)
        if (card == null || card.autopayDay == null) {
          flows += CashFlow(day, item.label, item.amountOn(day))
        } else if (card in unpaid && day <= statementCutoff(card, today)) {
          setCharged(card.name, chargedOn(card.name) - item.amountOn(day))
        }
      }

      // Only the next autopay is known, since later statements haven't happened yet.
      for (card in unpaid.filter { onDay(day.year, day.monthValue, it.autopayDay!!) == day }) {
        // A card the bank owes money on (a refund left a credit) has nothing to take, and never pays checking.
        val owed = card.balanceCents + chargedOn(card.name)
        if (owed > 0) flows += CashFlow(day, "${card.name} autopay", -owed, true)
        unpaid.remove(card)
      }
    }
    return flows
  }

  /** The card a bill is charged to, or null when it comes out of checking or its card is gone. */
  private fun chargedTo(item: ScheduledItem, cards: List<BudgetAccount>): BudgetAccount? =
    item.account?.let { name -> cards.firstOrNull { it.name.equals(name, ignoreCase = true) } }

  /** The last day a charge still makes the card's next autopay. */
  private fun statementCutoff(card: BudgetAccount, today: LocalDate): LocalDate {
    val autopay = nextMonthDay(today.plusDays(1), card.autopayDay!!)
    val closeDay = card.closeDay ?: return autopay.minusDays(1)
    var close = onDay(autopay.year, autopay.monthValue, closeDay)
    if (close >= autopay) {
      val before = autopay.minusMonths(1)
      close = onDay(before.year, before.monthValue, closeDay)
    }
    return close
  }

  fun forecast(startCents: Long, today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): ForecastResult {
    var balance = startCents
    var lowest = startCents
    var lowestOn = today
    val flows = flows(today, days, items, cards, received).groupBy { it.date }
    for (offset in 1..days) {
      val day = today.plusDays(offset.toLong())
      balance += flows[day].orEmpty().sumOf { it.cents }
      if (balance < lowest) {
        lowest = balance
        lowestOn = day
      }
    }
    return ForecastResult(lowest, lowestOn, balance, today.plusDays(days.toLong()))
  }

  /** The lowest the balance gets on a day still to come, and when. Null with nothing ahead. */
  fun lowestAhead(startCents: Long, today: LocalDate, days: Int, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): Pair<Long, LocalDate>? {
    val flows = flows(today, days, items, cards, received).groupBy { it.date }
    var balance = startCents
    var lowest: Pair<Long, LocalDate>? = null
    for (offset in 1..days) {
      val day = today.plusDays(offset.toLong())
      val onDay = flows[day] ?: continue
      balance += onDay.sumOf { it.cents }
      if (lowest == null || balance < lowest.first) lowest = balance to day
    }
    return lowest
  }

  /** The bills and low point before the next expected paycheck lands. */
  fun untilPayday(startCents: Long, today: LocalDate, items: List<ScheduledItem>, cards: List<BudgetAccount>, received: List<PayDeposit>? = null): PaydayOutlook {
    val flows = flows(today, FORECAST_DAYS, items, cards, received)
    val payday = flows.firstOrNull { it.cents > 0 && !it.isCard }
    val before = flows.filter { payday == null || it.date < payday.date }

    var balance = startCents
    var lowest = startCents
    var lowestOn = today
    for ((date, day) in before.groupBy { it.date }) {
      balance += day.sumOf { it.cents }
      if (balance < lowest) {
        lowest = balance
        lowestOn = date
      }
    }
    return PaydayOutlook(payday, lowest, lowestOn, before.filter { it.cents < 0 })
  }

  /** The expected date a real deposit belongs to, nearest first. Null if it's too far off in date or amount. */
  fun expectedNear(item: ScheduledItem, date: LocalDate, cents: Long?): LocalDate? =
    (-PAY_MATCH_DAYS..PAY_MATCH_DAYS).sortedBy { abs(it) }
      .map { date.plusDays(it.toLong()) }
      .filter { falls(item, it) }
      .firstOrNull { day -> cents == null || near(cents, item.amountCents) || near(cents, item.amountOn(day)) }

  private fun near(amount: Long, expected: Long): Boolean = abs(amount - expected) * 5 <= expected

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
