package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.atDay
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.monthValue
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMonths
import io.github.dl4p1n.waypoint.core.time.plusWeeks
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.yearMonth

/** How often an RRULE steps. SECONDLY to HOURLY aren't supported. */
enum class Frequency { Daily, Weekly, Monthly, Yearly }

/** One BYDAY entry: a weekday, with an optional position such as 2 in "2TU" or -1 in "-1FR". */
data class ByDay(val ordinal: Int?, val day: DayOfWeek)

/**
 * The part of an RRULE Waypoint reads: FREQ DAILY to YEARLY, INTERVAL, COUNT, UNTIL, WKST, BYDAY (with positions for
 * MONTHLY and YEARLY), BYMONTHDAY (negative too) and BYMONTH. [supported] is false when the rule has a part Waypoint
 * can't read (BYSETPOS, BYWEEKNO, BYYEARDAY, BYHOUR and below, or SECONDLY to HOURLY): then only the first
 * occurrence is kept. [until] is the raw UNTIL value, read against the series by the parser.
 */
data class RecurrenceRule(
  val frequency: Frequency,
  val interval: Int = 1,
  val count: Int? = null,
  val until: String? = null,
  val weekStart: DayOfWeek = DayOfWeek.MONDAY,
  val byDay: List<ByDay> = emptyList(),
  val byMonthDay: List<Int> = emptyList(),
  val byMonth: List<Int> = emptyList(),
  val supported: Boolean = true,
) {
  /**
   * The dates this rule makes from [start], in order, starting with [start] itself (DTSTART is always the first
   * occurrence, as RFC 5545 says). [accept] gets each date and returns false to stop. Stepping also stops once a
   * period begins after [lastDate].
   */
  fun dates(start: LocalDate, lastDate: LocalDate, accept: (LocalDate) -> Boolean) {
    if (!accept(start) || !supported) return
    val weekZero = start.minusDays(((start.dayOfWeek.isoDayNumber - weekStart.isoDayNumber + 7) % 7).toLong())
    val step = interval.coerceAtLeast(1).toLong()
    var period = 0L
    while (period < MAX_PERIODS) {
      val first: LocalDate
      val candidates: List<LocalDate>
      when (frequency) {
        Frequency.Daily -> {
          first = start.plusDays(period * step)
          candidates = listOf(first).filter { matchesFilters(it, weekdays = true) }
        }
        Frequency.Weekly -> {
          first = weekZero.plusWeeks(period * step)
          val days = byDay.map { it.day }.ifEmpty { listOf(start.dayOfWeek) }
          candidates = (0L until 7L).map { first.plusDays(it) }
            .filter { it.dayOfWeek in days && matchesFilters(it, weekdays = false) }
        }
        Frequency.Monthly -> {
          val month = start.yearMonth.plusMonths(period * step)
          first = month.atDay(1)
          candidates = if (byMonth.isEmpty() || month.monthValue in byMonth) monthDates(month, start) else emptyList()
        }
        Frequency.Yearly -> {
          val year = start.year + period * step
          if (year > MAX_YEAR) return
          first = LocalDate(year.toInt(), 1, 1)
          candidates = yearDates(year.toInt(), start)
        }
      }
      if (first.isAfter(lastDate)) return
      for (date in candidates.distinct().sorted()) {
        if (date.isAfter(start) && !accept(date)) return
      }
      period++
    }
  }

  private fun matchesFilters(date: LocalDate, weekdays: Boolean): Boolean {
    if (byMonth.isNotEmpty() && date.monthValue !in byMonth) return false
    if (byMonthDay.isNotEmpty() && byMonthDay.none { dayMatches(date, it) }) return false
    if (weekdays && byDay.isNotEmpty() && byDay.none { it.day == date.dayOfWeek }) return false
    return true
  }

  private fun dayMatches(date: LocalDate, monthDay: Int): Boolean {
    val length = date.lengthOfMonth()
    return date.day == if (monthDay > 0) monthDay else length + 1 + monthDay
  }

  /** The dates in one month from BYDAY and BYMONTHDAY, or DTSTART's day of the month when neither is given. */
  private fun monthDates(month: YearMonth, start: LocalDate): List<LocalDate> {
    if (byDay.isNotEmpty()) {
      val days = byDay.flatMap { entry ->
        val all = generateSequence(nextOrSame(month.atDay(1), entry.day)) { it.plusWeeks(1) }
          .takeWhile { it.yearMonth == month }
          .toList()
        positioned(all, entry.ordinal)
      }
      return if (byMonthDay.isEmpty()) days else days.filter { date -> byMonthDay.any { dayMatches(date, it) } }
    }
    val numbers = byMonthDay.map { if (it > 0) it else month.lengthOfMonth() + 1 + it }.ifEmpty { listOf(start.day) }
    return numbers.filter { it in 1..month.lengthOfMonth() }.map { month.atDay(it) }
  }

  private fun yearDates(year: Int, start: LocalDate): List<LocalDate> = when {
    byMonth.isNotEmpty() -> byMonth.filter { it in 1..12 }.flatMap { monthDates(YearMonth(year, it), start) }
    byDay.isNotEmpty() && byMonthDay.isEmpty() -> byDay.flatMap { entry ->
      val all = generateSequence(nextOrSame(LocalDate(year, 1, 1), entry.day)) { it.plusWeeks(1) }
        .takeWhile { it.year == year }
        .toList()
      positioned(all, entry.ordinal)
    }
    byMonthDay.isNotEmpty() -> (1..12).flatMap { monthDates(YearMonth(year, it), start) }
    else -> {
      val month = YearMonth(year, start.monthValue)
      if (start.day <= month.lengthOfMonth()) listOf(month.atDay(start.day)) else emptyList()
    }
  }

  private fun positioned(all: List<LocalDate>, ordinal: Int?): List<LocalDate> = when {
    ordinal == null -> all
    ordinal > 0 -> listOfNotNull(all.getOrNull(ordinal - 1))
    else -> listOfNotNull(all.getOrNull(all.size + ordinal))
  }

  /** TemporalAdjusters.nextOrSame: [date], or the first [day] after it. */
  private fun nextOrSame(date: LocalDate, day: DayOfWeek): LocalDate =
    date.plusDays(((day.isoDayNumber - date.dayOfWeek.isoDayNumber + 7) % 7).toLong())

  companion object {
    /** java.time's LocalDate.MAX.year, past which a yearly rule stops. */
    private const val MAX_YEAR = 999_999_999L

    /** A safety stop for rules that never make a date, such as BYMONTHDAY=30;BYMONTH=2. */
    private const val MAX_PERIODS = 100_000L

    private val unsupportedParts = setOf("BYSETPOS", "BYWEEKNO", "BYYEARDAY", "BYHOUR", "BYMINUTE", "BYSECOND")
    private val weekdays = mapOf(
      "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY,
      "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY,
    )
    private val byDayPattern = Regex("^([+-]?[0-9]{1,2})?(MO|TU|WE|TH|FR|SA|SU)$")

    /** Reads an RRULE value. A FREQ Waypoint can't read gives an unsupported rule, which keeps the first occurrence. */
    fun parse(text: String): RecurrenceRule {
      val parts = text.split(';').mapNotNull { part ->
        val equals = part.indexOf('=')
        if (equals <= 0) null else part.substring(0, equals).trim().uppercase() to part.substring(equals + 1).trim()
      }.toMap()
      val frequency = when (parts["FREQ"]?.uppercase()) {
        "DAILY" -> Frequency.Daily
        "WEEKLY" -> Frequency.Weekly
        "MONTHLY" -> Frequency.Monthly
        "YEARLY" -> Frequency.Yearly
        else -> return RecurrenceRule(Frequency.Daily, supported = false)
      }
      var supported = parts.keys.none { it in unsupportedParts }
      fun numbers(name: String): List<Int> = parts[name]?.split(',')?.mapNotNull {
        it.trim().toIntOrNull() ?: run { supported = false; null }
      } ?: emptyList()

      val byDay = parts["BYDAY"]?.split(',')?.mapNotNull { entry ->
        val match = byDayPattern.find(entry.trim().uppercase()) ?: run { supported = false; return@mapNotNull null }
        val ordinal = match.groupValues[1].takeIf { it.isNotEmpty() }?.removePrefix("+")?.toInt()
        // A position only means something for MONTHLY and YEARLY.
        val kept = if (frequency == Frequency.Monthly || frequency == Frequency.Yearly) ordinal else null
        if (kept == 0) { supported = false; return@mapNotNull null }
        ByDay(kept, weekdays.getValue(match.groupValues[2]))
      } ?: emptyList()
      val byMonthDay = numbers("BYMONTHDAY").filter { it != 0 && it in -31..31 }
      val byMonth = numbers("BYMONTH").filter { it in 1..12 }
      val interval = parts["INTERVAL"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1
      val count = parts["COUNT"]?.toIntOrNull()?.takeIf { it > 0 }
      val weekStart = weekdays[parts["WKST"]?.uppercase()] ?: DayOfWeek.MONDAY
      return RecurrenceRule(frequency, interval, count, parts["UNTIL"], weekStart, byDay, byMonthDay, byMonth, supported)
    }
  }
}
