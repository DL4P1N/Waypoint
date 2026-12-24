package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.money.Cents
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime

/** One stretch of work on a day, in local time, as the PC's WorkShift. A commute of 0 is working from home. */
data class WorkShift(val date: LocalDate, val start: LocalTime, val end: LocalTime, val commuteMinutes: Int = DEFAULT_COMMUTE_MINUTES) {
  val starts: LocalDateTime get() = date.atTime(start)

  /** One that ends at or before the time it starts runs past midnight. */
  val ends: LocalDateTime get() = (if (end > start) date else date.plusDays(1)).atTime(end)

  val leaveAt: LocalDateTime get() = starts.minusMinutes(commuteMinutes.toLong())

  /** Working from home: no commute, so there is nothing to leave for. */
  val isRemote: Boolean get() = commuteMinutes == 0

  val isMorning: Boolean get() = start < NOON

  companion object {
    const val DEFAULT_COMMUTE_MINUTES = 15
  }
}

/** One regular weekly shift, as the Settings page lists it. */
data class WeeklyHours(val day: DayOfWeek, val start: LocalTime, val end: LocalTime)

/** A one-off date. Start and end are null for a day off. */
data class WorkDate(val date: LocalDate, val start: LocalTime?, val end: LocalTime?) {
  val isDayOff: Boolean get() = start == null
}

/**
 * The PC's work hours (WaypointDatabase.Bedtime.cs and ManualControls.cs): regular hours per weekday, and one-off
 * dates that take the place of that day's usual hours, a day off included. Pure, so it's the same on any clock.
 */
object Work {
  const val QUESTION = "What days and hours do you work? For example, Mondays 9 to 5."
  const val TIMES_HINT = "Try times like 9:00 AM and 5:00 PM, or 9-5 in the first box."
  const val PICK_A_DAY = "Pick at least one day."
  const val RATE_HINT = "Try an amount like 20.00."
  const val REMOTE_NOTE = "With no commute, nothing says to leave for work. It says when work starts."
  const val NO_WEEKLY = "No regular hours yet."
  const val NO_DATES = "Nothing coming up."
  const val HOURLY_RATE_KEY = "hourly_rate"
  const val COMMUTE_KEY = "work_commute_minutes"
  const val MAX_HOURLY_RATE_CENTS = 100_000L

  /** Monday first, as the PC's Settings lists the days. */
  val WEEK: List<DayOfWeek> =
    listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

  private val PLAIN_AMOUNT = Regex("^\\d*\\.?\\d*$")
  private val RANGE_SPLIT = Regex("\\s*(?:-|\u2013|\\bto\\b|\\buntil\\b|\\btil\\b)\\s*", RegexOption.IGNORE_CASE)
  private val RANGE_CLOCK = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s*([ap])?\\.?\\s*m?\\.?$", RegexOption.IGNORE_CASE)
  private val BOX_12H = Regex("^(\\d{1,2})(?::(\\d{2}))?\\s?([AP]M)$")
  private val BOX_24H = Regex("^(\\d{1,2}):(\\d{2})$")

  /** A day's shifts, soonest first: that date's one-off entries if it has any, else its regular hours. */
  fun shiftsOn(date: LocalDate, weekly: List<WeeklyHours>, dates: List<WorkDate>, commuteMinutes: Int): List<WorkShift> {
    val dated = dates.filter { it.date == date }
    val hours = if (dated.isNotEmpty()) dated.map { it.start to it.end } else weekly.filter { it.day == date.dayOfWeek }.map { it.start to it.end }
    return hours.mapNotNull { (start, end) -> if (start == null || end == null) null else WorkShift(date, start, end, commuteMinutes) }.sortedBy { it.start }
  }

  /** The regular week, Monday first, as GetWeeklyHours. */
  fun ordered(weekly: List<WeeklyHours>): List<WeeklyHours> = weekly.sortedWith(compareBy({ WEEK.indexOf(it.day) }, { it.start }))

  /** "9:00 AM to 5:00 PM". */
  fun hours(start: LocalTime, end: LocalTime): String = "${EveningClock.clock(start)} to ${EveningClock.clock(end)}"

  /** "Monday", as the PC names a DayOfWeek. */
  fun dayName(day: DayOfWeek): String = EveningClock.dayName(day)

  /** The PC's stored form of a day: its DayOfWeek name, "Monday". */
  fun readDay(text: String): DayOfWeek? = WEEK.firstOrNull { dayName(it) == text }

  fun weeklyRow(hours: WeeklyHours): String = "${dayName(hours.day)}  ${hours(hours.start, hours.end)}"

  fun weeklyRemoveLabel(hours: WeeklyHours): String = "Remove ${dayName(hours.day)}"

  fun dateRow(date: WorkDate): String = "${EveningClock.shortDay(date.date)}  ${if (date.isDayOff) "off" else hours(date.start!!, date.end!!)}"

  fun dateRemoveLabel(date: LocalDate): String = "Remove ${EveningClock.monthDay(date)}"

  fun shiftDateButton(date: LocalDate): String = EveningClock.shortDay(date)

  fun weeklySaved(days: List<DayOfWeek>, start: LocalTime, end: LocalTime): String =
    "Work saved: ${days.joinToString(", ") { dayName(it) }}, ${hours(start, end)}."

  fun weeklyRemoved(days: List<DayOfWeek>): String = "Off your regular hours: ${days.joinToString(", ") { dayName(it) }}."

  fun weeklyKept(day: DayOfWeek): String = "${dayName(day)} has other hours now, so those were kept."

  fun shiftSaved(date: LocalDate, start: LocalTime, end: LocalTime): String = "Work saved: ${EveningClock.longDay(date)}, ${hours(start, end)}."

  fun dayOffSaved(date: LocalDate): String = "Off work ${EveningClock.longDay(date)}."

  fun dateRemoved(date: LocalDate): String = "${EveningClock.longDay(date)} is back to the usual hours."

  fun dateKept(date: LocalDate): String = "${EveningClock.longDay(date)} has something else set now, so that was kept."

  fun commuteSaved(minutes: Int): String = "Commute saved: $minutes minutes."

  fun rateSaved(cents: Long): String = "Hourly rate is now ${money(cents)}. Paychecks are estimated from your shifts at that rate."

  /** "$1,234.50", as the PC's Briefing.Money (String.format("%,.2f") on the Android app). */
  fun money(cents: Long): String {
    val plain = Decimal.of(cents, 2).toPlainString()
    val negative = plain.startsWith("-")
    val digits = plain.removePrefix("-")
    val whole = digits.substringBefore('.')
    val grouped = whole.reversed().chunked(3).joinToString(",").reversed()
    return "$" + (if (negative) "-" else "") + grouped + "." + digits.substringAfter('.')
  }

  /** A typed amount in cents, as the PC's ParseCents: "$20", "20.5", "1,000.00". Null when it can't be read or is past [Cents.MAX]. */
  fun parseCents(text: String): Long? {
    val clean = text.trim().replace("$", "").replace(",", "")
    if (clean.isEmpty() || !PLAIN_AMOUNT.matches(clean) || clean == ".") return null
    return Cents.of(Decimal.parse(clean), RoundingMode.HALF_UP)
  }

  /** A rate the PC would take: above zero and at most $1,000 an hour. */
  fun rateProblem(cents: Long?): Boolean = cents == null || cents <= 0 || cents > MAX_HOURLY_RATE_CENTS

  /** The rate as the PC stores it in preferences: invariant dollars, "20" or "22.5". */
  fun storeRate(cents: Long): String = Decimal.of(cents, 2).stripTrailingZeros().toPlainString()

  /** A stored rate in cents, or null when it's missing or can't be read. */
  fun readRate(text: String?): Long? =
    text?.trim()?.let { Decimal.parseOrNull(it) }?.takeIf { it.signum() > 0 }?.let { Cents.of(it, RoundingMode.HALF_UP) }

  /** The rate's box, "20.00", or empty until a rate is set (the box's hint shows an example). */
  fun rateText(cents: Long?): String = cents?.let { Decimal.of(it, 2).toPlainString() } ?: ""

  fun readCommute(text: String?): Int? = text?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

  /**
   * The hours typed in a start and end box, as the PC's ReadHours. The start box can also hold the whole range, such
   * as "9-5", "9am-5pm", "10:30 to 2" or "13:00-17:00", with the end box left empty.
   */
  fun readHours(startText: String, endText: String): Pair<LocalTime, LocalTime>? {
    if (endText.trim().isEmpty()) readRange(startText)?.let { return it }
    val start = parseTime(startText) ?: return null
    val end = parseTime(endText) ?: return null
    return start to end
  }

  /**
   * A range in one box. Without AM or PM it's read as work hours: a start from 1 to 6 is in the afternoon, and an end
   * that would come before the start is in the afternoon too, so "9-5" is 9:00 AM to 5:00 PM.
   */
  private fun readRange(text: String): Pair<LocalTime, LocalTime>? {
    val parts = text.trim().split(RANGE_SPLIT)
    if (parts.size != 2) return null
    val first = readClock(parts[0]) ?: return null
    val second = readClock(parts[1]) ?: return null
    var start = first.first
    var end = second.first
    if (first.second == null && second.second == null) {
      if (start.hour in 1..6) start = start.plusHours(12)
      if (end <= start && end.hour < 12) end = end.plusHours(12)
    } else if (first.second == null && start.hour < 12 && start.plusHours(12) < end) {
      // "1-5pm" is 1 PM to 5 PM, while "9-5pm" stays 9 AM to 5 PM.
      start = start.plusHours(12)
    } else if (second.second == null && end <= start && end.hour < 12) {
      end = end.plusHours(12)
    }
    return if (start == end) null else start to end
  }

  /** One time from a range: "9", "9:30", "9am", "5 pm" or "17:00", and whether it said AM or PM. */
  private fun readClock(text: String): Pair<LocalTime, String?>? {
    val match = RANGE_CLOCK.matchEntire(text.trim()) ?: return null
    var hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
    val meridiem = match.groupValues[3].takeIf { it.isNotEmpty() }?.uppercase()
    if (minute > 59 || hour > 23 || (meridiem != null && hour !in 1..12)) return null
    if (meridiem == "P" && hour < 12) hour += 12 else if (meridiem == "A" && hour == 12) hour = 0
    return LocalTime(hour, minute) to meridiem
  }

  /** One time in a box, as the PC's PickDateWindow.TimeFormats: "9:30 PM", "9:30PM", "9 PM", "9PM" or "21:30". */
  fun parseTime(text: String): LocalTime? {
    val t = text.trim().uppercase()
    BOX_12H.matchEntire(t)?.let { m ->
      val hour = m.groupValues[1].toInt()
      val minute = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
      if (hour !in 1..12 || minute > 59) return null
      if (m.groupValues[2].isEmpty() && t.contains(':')) return null
      val h24 = (hour % 12) + if (m.groupValues[3] == "PM") 12 else 0
      return LocalTime(h24, minute)
    }
    BOX_24H.matchEntire(t)?.let { m ->
      val hour = m.groupValues[1].toInt()
      val minute = m.groupValues[2].toInt()
      if (hour > 23 || minute > 59) return null
      return LocalTime(hour, minute)
    }
    return null
  }
}
