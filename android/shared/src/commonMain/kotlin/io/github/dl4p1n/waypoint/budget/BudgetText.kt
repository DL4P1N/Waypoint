package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.MathContext
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import io.github.dl4p1n.waypoint.core.money.toDecimalOrNull
import io.github.dl4p1n.waypoint.core.time.monthValue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.isoDayNumber

/*
 * The few .NET behaviours the budget's figures and wording depend on, so the phone writes exactly what the PC does:
 * InvariantCulture dates ("MMM d", "MMMM yyyy"), "$#,##0.00" money, decimal division (which keeps at most 28 to 29
 * digits, so a result can land a hair past a whole number), and the PC's own text parsing.
 */
object BudgetText {
  private val monthShort = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
  private val monthLong = arrayOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
  private val dayShort = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
  private val dayLong = arrayOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

  /** Briefing.Money: "$1,234.56", and "-$12.50" below zero. */
  fun money(cents: Long): String {
    val negative = cents < 0
    // Long.MIN_VALUE has no positive Long, so the digits come from the Decimal.
    val digits = Decimal.of(cents).abs().toPlainString().padStart(3, '0')
    val dollars = digits.dropLast(2).trimStart('0').ifEmpty { "0" }
    return (if (negative) "-$" else "$") + grouped(dollars) + "." + digits.takeLast(2)
  }

  /** An estimate to the nearest dollar, rounded half away from zero: "$1,235". */
  fun wholeDollars(cents: Long): String {
    val dollars = Decimal.of(cents).movePointLeft(2).setScale(0, RoundingMode.HALF_UP)
    return (if (dollars.signum() < 0) "-$" else "$") + grouped(dollars.abs().toPlainString())
  }

  private fun grouped(digits: String): String {
    val out = StringBuilder()
    digits.forEachIndexed { index, char ->
      if (index > 0 && (digits.length - index) % 3 == 0) out.append(',')
      out.append(char)
    }
    return out.toString()
  }

  /** "MMM d", such as "Dec 9". */
  fun short(date: LocalDate): String = "${monthShort[date.monthValue - 1]} ${date.day}"

  /** "MMMM", such as "December". */
  fun monthName(date: LocalDate): String = monthLong[date.monthValue - 1]

  /** "MMMM yyyy", such as "December 2026". */
  fun monthYear(date: LocalDate): String = "${monthName(date)} ${date.year}"

  /** "ddd, MMM d", such as "Wed, Dec 9". */
  fun dayAndDate(date: LocalDate): String = "${dayShort[date.dayOfWeek.isoDayNumber - 1]}, ${short(date)}"

  /** DayOfWeek.ToString(): "Monday". */
  fun dayName(day: DayOfWeek): String = dayLong[day.isoDayNumber - 1]

  /** "MMM d, h:mm tt", such as "Dec 9, 3:05 PM". */
  fun shortWithTime(at: LocalDateTime): String {
    val hour = if (at.hour % 12 == 0) 12 else at.hour % 12
    return "${short(at.date)}, $hour:${at.minute.toString().padStart(2, '0')} ${if (at.hour < 12) "AM" else "PM"}"
  }

  /** A share as "P0" writes it in en-US, the PC's culture: rounded half away from zero, then "%", such as "31%". */
  fun percent(share: Decimal): String = share.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toPlainString() + "%"

  /** A day of the month as it's said: 1st, 2nd, 3rd, 11th, 22nd. */
  fun ordinal(day: Int): String =
    day.toString() + if (day % 100 in 11..13) "th" else when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

  // ---- .NET decimal ----

  private val decimalMax = Decimal.parse("79228162514264337593543950335")
  private val wide = MathContext(80, RoundingMode.HALF_EVEN)

  /**
   * A value as a .NET decimal holds it: at most 28 places, and no more digits than fit in 96 bits, rounded half to
   * even. Division and multiplication land here, which is why 28600 / (52 / 12) is a hair over 6600 on the PC.
   */
  fun fit(exact: Decimal): Decimal {
    var scale = minOf(28, maxOf(exact.scale, 0))
    while (scale >= 0) {
      val rounded = exact.setScale(scale, RoundingMode.HALF_EVEN)
      if (rounded.unscaledValue().abs() <= decimalMax) return rounded
      scale--
    }
    throw ArithmeticException("Too large for a decimal: $exact")
  }

  /** Decimal division as the PC does it. */
  fun divide(dividend: Decimal, divisor: Decimal): Decimal = fit(dividend.divide(divisor, wide).let { if (it.scale < 0) it.setScale(0) else it })

  /** Decimal multiplication as the PC does it. */
  fun multiply(left: Decimal, right: Decimal): Decimal = fit(left.multiply(right))

  fun dec(value: Long): Decimal = Decimal.of(value)

  /** (decimal)someDouble: the double rounded to 15 significant digits. */
  fun decOf(value: Double): Decimal = Decimal.ofExactDouble(value).round(MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros().let { if (it.scale < 0) it.setScale(0) else it }

  /** "0.##": up to two places, rounded half away from zero, with no trailing zeros. */
  fun upToTwoPlaces(value: Decimal): String = value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale < 0) it.setScale(0) else it }.toPlainString()

  /** "0.00". */
  fun twoPlaces(value: Decimal): String = value.setScale(2, RoundingMode.HALF_UP).toPlainString()

  /** decimal.TryParse with NumberStyles.Number: spaces around, a sign, thousands commas and a decimal point. */
  fun parseDecimal(text: String?): Decimal? {
    val trimmed = text?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    val plain = trimmed.replace(",", "")
    if (!Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)").matches(plain)) return null
    return plain.toDecimalOrNull()
  }

  /** long.TryParse / int.TryParse with NumberStyles.Integer: spaces around and a sign. */
  fun parseLong(text: String?): Long? = text?.trim()?.let { if (Regex("[+-]?\\d+").matches(it)) it.toLongOrNull() else null }

  fun parseInt(text: String?): Int? = text?.trim()?.let { if (Regex("[+-]?\\d+").matches(it)) it.toIntOrNull() else null }

  // ---- Dates and times as the tables keep them ----

  /** A "yyyy-MM-dd" date, or null when it isn't one. */
  fun date(text: String?): LocalDate? = text?.trim()?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

  /** A time such as "09:00", "9:00" or "21:30:00". */
  fun time(text: String): LocalTime {
    val parts = text.trim().split(':')
    val seconds = parts.getOrNull(2)?.toDouble() ?: 0.0
    return LocalTime(parts[0].toInt(), parts[1].toInt(), seconds.toInt(), ((seconds - seconds.toInt()) * 1_000_000_000).toLong().toInt())
  }

  /**
   * A moment as local wall time. Wall time without an offset is taken as it stands; one with an offset (a PC
   * DateTimeOffset such as "2026-12-08T09:15:00.0000000-06:00") is moved into [zone], as the PC's LocalDateTime does.
   */
  fun wallTime(text: String?, zone: TimeZone): LocalDateTime? {
    val trimmed = text?.trim() ?: return null
    runCatching { return LocalDateTime.parse(trimmed) }
    parseOffsetMoment(trimmed)?.let { return it.toLocalDateTime(zone) }
    runCatching { return LocalDate.parse(trimmed).atStartOfDay() }
    runCatching { return LocalDateTime.parse(trimmed.replace(' ', 'T')) }
    return null
  }

  // ---- Text ----

  /**
   * Text in lower case as .NET's ToLowerInvariant has it, for finding a merchant whatever its case: each letter on its
   * own, so a Greek sigma is the same letter at the end of a word, and a dotted capital I stays as it is.
   */
  fun fold(text: String): String = buildString(text.length) { for (char in text) append(if (char == '\u0130') char else char.lowercaseChar()) }

  /** TextInfo.ToTitleCase on lower-case text: each word's first letter up, where digits and apostrophes stay inside a word. */
  fun titleCase(lower: String): String {
    val out = StringBuilder()
    var inWord = false
    for (char in lower) {
      when {
        char.isLetter() -> {
          out.append(if (inWord) char else char.titlecaseChar())
          inWord = true
        }
        char == '\'' -> out.append(char)
        isWordSeparator(char) -> {
          out.append(char)
          inWord = false
        }
        else -> out.append(char)
      }
    }
    return out.toString()
  }

  private fun isWordSeparator(char: Char): Boolean = when (char.category) {
    CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR, CharCategory.CONTROL, CharCategory.FORMAT,
    CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
    CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION, CharCategory.MATH_SYMBOL,
    CharCategory.CURRENCY_SYMBOL, CharCategory.MODIFIER_SYMBOL, CharCategory.OTHER_SYMBOL -> true
    else -> false
  }

  /** Whether [text] holds [part], case ignored, as String.Contains with OrdinalIgnoreCase. */
  fun has(text: String, part: String): Boolean = text.contains(part, ignoreCase = true)

  /** Distinct, case ignored, keeping each first spelling, as Distinct(StringComparer.OrdinalIgnoreCase). */
  fun distinctIgnoringCase(names: Iterable<String>): List<String> {
    val kept = mutableListOf<String>()
    for (name in names) if (kept.none { it.equals(name, ignoreCase = true) }) kept += name
    return kept
  }

  /** GroupBy with OrdinalIgnoreCase: groups in first-seen order, each keyed by its first spelling. */
  fun <T> groupIgnoringCase(items: Iterable<T>, key: (T) -> String): List<Pair<String, List<T>>> {
    val groups = mutableListOf<Pair<String, MutableList<T>>>()
    for (item in items) {
      val name = key(item)
      val group = groups.firstOrNull { it.first.equals(name, ignoreCase = true) }
      if (group == null) groups += name to mutableListOf(item) else group.second += item
    }
    return groups
  }
}
