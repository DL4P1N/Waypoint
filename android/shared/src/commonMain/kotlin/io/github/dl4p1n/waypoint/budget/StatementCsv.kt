package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.budget.RestaurantPurchases
import io.github.dl4p1n.waypoint.core.money.Cents
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** A bank file's bytes as text, read as the PC's File.ReadAllText reads them. */
object StatementText {
  /** The biggest file read, as the PC's FileReader.MaxBytes. */
  const val MAX_BYTES = 10L * 1024 * 1024

  /** What's said for a file over [MAX_BYTES], in the PC's words. */
  fun tooBig(name: String): String = "$name is over ${MAX_BYTES / 1024 / 1024} MB, which is more than I can read."

  /** A byte order mark says UTF-8, UTF-16 or UTF-32 and isn't part of the text; without one it's UTF-8. */
  fun decode(bytes: ByteArray): String {
    fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
    return when {
      starts(0xEF, 0xBB, 0xBF) -> bytes.decodeToString(3, bytes.size)
      starts(0xFF, 0xFE, 0x00, 0x00) -> utf32(bytes, 4, littleEndian = true)
      starts(0x00, 0x00, 0xFE, 0xFF) -> utf32(bytes, 4, littleEndian = false)
      starts(0xFF, 0xFE) -> utf16(bytes, 2, littleEndian = true)
      starts(0xFE, 0xFF) -> utf16(bytes, 2, littleEndian = false)
      else -> bytes.decodeToString()
    }
  }

  /** UTF-16 after a byte order mark. A lone byte at the end, or a half of a pair on its own, reads as U+FFFD. */
  private fun utf16(bytes: ByteArray, from: Int, littleEndian: Boolean): String {
    val units = CharArray((bytes.size - from) / 2) { index ->
      val a = bytes[from + index * 2].toInt() and 0xFF
      val b = bytes[from + index * 2 + 1].toInt() and 0xFF
      (if (littleEndian) b shl 8 or a else a shl 8 or b).toChar()
    }
    val out = StringBuilder(units.size + 1)
    var i = 0
    while (i < units.size) {
      val unit = units[i]
      when {
        unit.isHighSurrogate() && i + 1 < units.size && units[i + 1].isLowSurrogate() -> {
          out.append(unit).append(units[i + 1])
          i += 2
          continue
        }
        unit.isSurrogate() -> out.append(REPLACEMENT)
        else -> out.append(unit)
      }
      i++
    }
    if ((bytes.size - from) % 2 != 0) out.append(REPLACEMENT)
    return out.toString()
  }

  /** UTF-32 after a byte order mark. Anything that isn't a code point, or a short end, reads as U+FFFD. */
  private fun utf32(bytes: ByteArray, from: Int, littleEndian: Boolean): String {
    val out = StringBuilder()
    var i = from
    while (i + 4 <= bytes.size) {
      val b = IntArray(4) { bytes[i + it].toInt() and 0xFF }
      val point = if (littleEndian) (b[3] shl 24) or (b[2] shl 16) or (b[1] shl 8) or b[0] else (b[0] shl 24) or (b[1] shl 16) or (b[2] shl 8) or b[3]
      when {
        point < 0 || point > 0x10FFFF || point in 0xD800..0xDFFF -> out.append(REPLACEMENT)
        point >= 0x10000 -> out.append((0xD800 + ((point - 0x10000) shr 10)).toChar()).append((0xDC00 + ((point - 0x10000) and 0x3FF)).toChar())
        else -> out.append(point.toChar())
      }
      i += 4
    }
    if (i < bytes.size) out.append(REPLACEMENT)
    return out.toString()
  }

  private const val REPLACEMENT = '\uFFFD'
}

/** Why a bank file couldn't be imported, in the PC's words (its FormatException). */
open class StatementProblem(message: String) : Exception(message)

/** A record's cells. [broken] is set when its line had to be read on its own, such as after a stray quote. */
data class CsvRecord(val cells: List<String>, val broken: Boolean)

/** A purchase or payment read from a bank file. [key] is set when the reader names its own import key. */
data class ImportedTransaction(
  val date: LocalDate,
  val description: String,
  val amountCents: Long,
  val key: String? = null,
  /** The bank's category as the names it might go by here, best first, or null. */
  val suggestedCategories: List<String>? = null,
  /** Set when the bank files it as eating out. */
  val restaurant: Boolean = false,
)

/** What a card export holds. [unreadable] counts the rows with no date or amount that could be read. */
data class CardExport(val purchases: List<ImportedTransaction>, val payments: List<ImportedTransaction>, val unreadable: Int)

enum class CheckingKind { Other, CardPayment, Spending }

/** A row from a checking export. Cents is signed, as the bank shows it. [card] is set for card payments. */
data class CheckingRow(val date: LocalDate, val description: String, val cents: Long, val kind: CheckingKind, val card: String? = null)

/**
 * The PC's CSV reading (CsvImport.Records, ReadRow and TryReadAmount in src/Waypoint.Core/Budget/CsvImport.cs), line
 * for line, so a file splits into the same cells and rows on both. [today] is only for a date with no year, which
 * .NET reads as this year.
 */
object StatementCsv {
  /** The most line breaks a quoted cell can hold before its opening quote is taken as a stray one. */
  private const val MAX_QUOTED_LINES = 5

  /** The longest a quoted cell can run over several lines before its opening quote is taken as a stray one. */
  private const val MAX_QUOTED_LENGTH = 2000

  /** The most places an amount's exponent moves its point, as decimal's 28. */
  private const val MAX_EXPONENT = 28

  /** What a data row turned out to be. */
  enum class RowRead { Transaction, Skip, Unreadable }

  /** A row's date and amount, when [RowRead.Transaction]. */
  data class Read(val kind: RowRead, val day: LocalDate? = null, val value: Decimal? = null)

  /**
   * The file's records, each split into cells. A quote opens a quoted cell only as the cell's first character. A
   * quoted cell that runs over more lines or text than a cell plausibly holds, a record over several lines without
   * the header's number of cells, or one whose later lines would each make a whole row on their own, is taken as a
   * stray quote: that line is read on its own and marked broken. Blank records are left out.
   */
  fun records(csv: String, delimiter: Char = ','): List<CsvRecord> {
    val lines = csv.split('\n')
    var columns: Int? = null
    var start = 0
    val records = ArrayList<CsvRecord>()
    while (start < lines.size) {
      var parsed = parseRecord(lines, start, MAX_QUOTED_LINES + 1, delimiter)
      var broken = false
      val used = parsed.used
      if (used > 1) {
        val count = columns
        val strays = !parsed.closed || (
          count != null && (parsed.cells.size != count || (start + 1 until start + used).any { i -> lines[i].count { it == delimiter } >= count - 1 })
          )
        if (strays) {
          parsed = parseRecord(lines, start, 1, delimiter).copy(used = 1)
          broken = true
        }
      }
      start += parsed.used
      if (parsed.cells.none { it.trim().isNotEmpty() }) continue
      if (columns == null) columns = parsed.cells.size
      records += CsvRecord(parsed.cells, broken)
    }
    return records
  }

  /** One line's cells. */
  fun cells(line: String, delimiter: Char): List<String> = parseRecord(listOf(line), 0, 1, delimiter).cells

  private data class Parsed(val cells: List<String>, val used: Int, val closed: Boolean)

  private fun parseRecord(lines: List<String>, start: Int, maxLines: Int, delimiter: Char): Parsed {
    val cells = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var justClosed = false
    var cellWasQuoted = false
    var quotedLength = 0
    var used = 0
    while (start + used < lines.size && used < maxLines) {
      val line = lines[start + used]
      used++
      for (character in line) {
        if (quoted) {
          quotedLength++
          if (character == '"') {
            quoted = false
            justClosed = true
          } else {
            cell.append(character)
          }
          continue
        }
        if (character == '"' && justClosed) {
          // Two quotes inside a quoted cell are one quote, and the cell carries on quoted.
          cell.append('"')
          quoted = true
          justClosed = false
          continue
        }
        justClosed = false
        when {
          character == '"' && !cellWasQuoted && cell.toString().trim().isEmpty() -> {
            cell.setLength(0)
            quoted = true
            cellWasQuoted = true
          }
          character == delimiter -> {
            cells += cell.toString()
            cell.setLength(0)
            cellWasQuoted = false
            quotedLength = 0
          }
          character == '\r' -> Unit
          else -> cell.append(character)
        }
      }
      if (!quoted) {
        cells += cell.toString()
        return Parsed(cells, used, true)
      }
      if (quotedLength > MAX_QUOTED_LENGTH) break
      cell.append('\n')
    }
    cells += cell.toString()
    return Parsed(cells, used, !quoted)
  }

  /**
   * Reads a row's date and amount. Totals, summary blocks and lines with no amount are passed over without counting as
   * unreadable: a row only counts as unreadable when it has an amount and something date-like that can't be read, or
   * when its line was broken.
   */
  fun readRow(record: CsvRecord, dateColumn: Int, amountColumn: Int, textColumn: Int, today: LocalDate, order: DateOrder): Read {
    if (record.broken) return Read(RowRead.Unreadable)
    val cells = record.cells
    val dateCell = if (dateColumn < cells.size) cells[dateColumn].trim() else ""
    val amountCell = if (amountColumn < cells.size) cells[amountColumn].trim() else ""
    if (amountCell.isEmpty() || dateCell.none { it in '0'..'9' } || (textColumn < cells.size && isSummary(cells[textColumn]))) return Read(RowRead.Skip)
    if (textColumn >= cells.size) return Read(RowRead.Unreadable)
    val day = readDate(dateCell, today, order) ?: return Read(RowRead.Unreadable)
    val value = readAmount(amountCell) ?: return Read(RowRead.Unreadable)
    return Read(RowRead.Transaction, day, value)
  }

  /** A line that sums others up, such as "Total" or "Total purchases", and not a shop with total in its name. */
  fun isSummary(description: String): Boolean = summary.matches(description.trim())

  private val summary = Regex(
    """^(?:(?:grand|statement|sub)[ -]?)?totals?(?: +(?:purchases?|payments?|debits?|credits?|charges?|fees?|amount|spent|spending|deposits?|withdrawals?|transactions?))?(?: +for +(?:the +)?(?:period|month|statement))? *:?$""",
    RegexOption.IGNORE_CASE,
  )

  /** Cents as the PC rounds them: Math.Round on a decimal, halves to even. For an amount [readAmount] gave, never past [Cents.MAX]. */
  fun cents(value: Decimal): Long = checkNotNull(Cents.of(value, RoundingMode.HALF_EVEN)) { "An amount past the most there can be" }

  private val amountPattern = Regex("""^(\()?([+-])?(\d+\.?\d*|\.\d+)(?:[eE]([+-]?\d+))?\s*([+-])?(\))?$""")

  /**
   * An amount as exports write it, with or without a dollar or pound sign (nothing is converted) and thousands commas, read as .NET's decimal.TryParse
   * with NumberStyles.Any does: a sign before or after, parentheses for a negative, and an exponent. An exponent past
   * 28 either way, more than decimal holds, or an amount past [Cents.MAX] is null, so its row counts as unreadable.
   */
  fun readAmount(cell: String): Decimal? {
    // A comma for the cents would read a hundred times over once the commas are taken out.
    if (StatementShape.centsComma.containsMatchIn(cell.trim())) return null
    val text = cell.replace(signThenDollar, "$1").replace("$", "").replace("£", "").replace(",", "").replace("¤", "").trim()
    val match = amountPattern.matchEntire(text) ?: return null
    val (open, lead, number, exponent, trail, close) = match.destructured
    if (open.isEmpty() != close.isEmpty()) return null
    if (lead.isNotEmpty() && trail.isNotEmpty()) return null
    if (open.isNotEmpty() && (lead.isNotEmpty() || trail.isNotEmpty())) return null
    var value = runCatching { Decimal.parse(if (number.endsWith('.')) number.dropLast(1) else number) }.getOrNull() ?: return null
    if (exponent.isNotEmpty()) value = value.scaleByPowerOfTen(exponent.toIntOrNull()?.takeIf { it in -MAX_EXPONENT..MAX_EXPONENT } ?: return null)
    if (Cents.of(value, RoundingMode.HALF_EVEN) == null) return null
    val negative = open.isNotEmpty() || lead == "-" || trail == "-"
    return if (negative) value.negate() else value
  }

  /** A sign with the dollar or pound sign after it, as in "- $12.00". */
  private val signThenDollar = Regex("""([-+])\s*[$£]\s*""")

  private val iso = Regex("""^(\d{4})-(\d{1,2})(?:-(\d{1,2}))?(?:T\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?)?$""")
  private val numeric = Regex("""^(\d{1,4})([/.-])(\d{1,2})(?:\2(\d{1,4}))?$""")

  /**
   * A date as .NET's DateOnly.TryParse reads one with the invariant culture: month first ("12/09/2026", "12-9-26",
   * "12.09.2026"), year first ("2026-12-09", "2026/12/09"), with month names ("Dec 9, 2026", "9 Dec 2026", "Wed, 09
   * Dec 2026"), or without a year. That's this year's, or last year's when it would be more than a week ahead, since a
   * statement tells what has happened: in January, "12/30" is last year's. A time after it is left out. With [order] day
   * first, a date of numbers that doesn't start with the year puts the day first instead. Null when it can't be read.
   */
  fun readDate(cell: String, today: LocalDate, order: DateOrder = DateOrder.MonthFirst): LocalDate? {
    val text = withoutTime(cell).let { if (order == DateOrder.DayFirst) StatementShape.swapped(it) else it }
    iso.matchEntire(text)?.let { m ->
      return on(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].ifEmpty { "1" }.toInt())
    }
    numeric.matchEntire(text)?.let { m ->
      val first = m.groupValues[1]
      val second = m.groupValues[3].toInt()
      val third = m.groupValues[4]
      return when {
        first.length == 4 -> if (third.isEmpty()) on(first.toInt(), second, 1) else on(first.toInt(), second, third.toInt())
        first.length > 2 -> null
        third.isEmpty() -> withoutYear(first.toInt(), second, today)
        else -> on(year(third) ?: return null, first.toInt(), second)
      }
    }
    return named(text, today)
  }

  /** A date with its month named, in any order .NET takes: "Dec 9, 2026", "9-Dec-2026", "December 9 2026", "Dec 2026". */
  private fun named(text: String, today: LocalDate): LocalDate? {
    val parts = text.split(Regex("""[\s,/.-]+""")).filter { it.isNotEmpty() }
    if (parts.isEmpty() || parts.size > 4) return null
    var month: Int? = null
    var weekday = false
    val numbers = ArrayList<String>()
    for (part in parts) {
      val lower = part.lowercase()
      val named = if (lower.length >= 3) monthNames.indexOfFirst { it.startsWith(lower) } else -1
      when {
        lower.all { it in '0'..'9' } -> numbers += part
        named >= 0 && month == null -> month = named + 1
        lower.length >= 3 && !weekday && weekdayNames.any { it.startsWith(lower) } -> weekday = true
        else -> return null
      }
    }
    val m = month ?: return null
    if (numbers.size > 2) return null
    val written = numbers.firstOrNull { it.length >= 3 }
    val rest = numbers - listOfNotNull(written).toSet()
    // A long run of digits is no year, and one too long for a number at all must not end the whole import.
    val year = written?.let { it.toIntOrNull()?.takeIf { value -> value <= MAX_YEAR } ?: return null }
    return when {
      numbers.isEmpty() -> null
      year != null && rest.isEmpty() -> on(year, m, 1)
      year != null && rest.size == 1 && rest[0].length <= 2 -> on(year, m, rest[0].toInt())
      year == null && numbers.size == 1 -> withoutYear(m, numbers[0].toInt(), today)
      year == null && numbers.size == 2 -> on(year(numbers[1]) ?: return null, m, numbers[0].toInt())
      else -> null
    }
  }

  private val monthNames = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
  private val weekdayNames = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

  /** A year as .NET reads it: two digits are 1950 to 2049. */
  private fun year(text: String): Int? {
    val value = text.toIntOrNull() ?: return null
    return when (text.length) {
      1, 2 -> if (value <= 49) 2000 + value else 1900 + value
      else -> value.takeIf { it >= 1 }
    }
  }

  /** The last year .NET takes. */
  private const val MAX_YEAR = 9999

  /** A date cell without a time after it, and without spaces around the marks in a date of numbers ("03 / 02 / 2026"). */
  fun withoutTime(cell: String): String {
    val text = cell.trim().replace(timeAfterDate, "")
    return if (spacedNumbers.matches(text)) text.replace(" ", "") else text
  }

  private val spacedNumbers = Regex("""[0-9]{1,4} *([/.-]) *[0-9]{1,2}(?: *\1 *[0-9]{1,4})?""")

  private val timeAfterDate = Regex("""\s+\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:\s*[AaPp][Mm])?$""")

  /** How far ahead a date with no year may be and still be this year's. */
  internal const val DAYS_AHEAD = 7

  /** Whether any date in a statement has no year, so what it's read as depends on the day it's read, whichever comes first in it. */
  internal fun hasYearlessDates(csv: String, today: LocalDate): Boolean = StatementShape.of(csv).dateCells().map(::withoutTime).any { text ->
    val named = text.any { it in 'a'..'z' || it in 'A'..'Z' }
    val numbers = digits.findAll(text).toList()
    numbers.size == (if (named) 1 else 2) && numbers.all { it.value.length <= 2 } &&
      (readDate(text, today) != null || readDate(text, today, DateOrder.DayFirst) != null)
  }

  private val digits = Regex("""\d+""")

  /** The year is picked first and the date made in it, so February 29 is never moved to the 28th. */
  private fun withoutYear(month: Int, day: Int, today: LocalDate): LocalDate? {
    val thisYear = on(today.year, month, day)
    return if (thisYear != null && today.daysUntil(thisYear) <= DAYS_AHEAD) thisYear else on(today.year - 1, month, day)
  }

  private fun on(year: Int, month: Int, day: Int): LocalDate? =
    try {
      LocalDate(year, month, day)
    } catch (_: IllegalArgumentException) {
      null
    }
}

/**
 * Reads card exports by their column names, as the PC's CsvImport does. A file with the rewards card's type column
 * (DEBIT or CREDIT) shows purchases as negative, and other files show them as positive. Card payments and rewards
 * credits are kept apart from purchases.
 */
object CardExports {
  /** Paying a card, or its rewards, isn't spending or a refund. The card profiles can add their own wording. */
  private val notSpendingWords = listOf("PAYMENT", "AUTOPAY", "STATEMENT CREDIT")

  private fun profiles(): StatementProfiles = BankProfiles.current.statements

  private fun isNotSpending(text: String): Boolean =
    (notSpendingWords + profiles().cards.flatMap { it.exportPaymentDescriptors + it.creditDescriptors }).any { text.contains(it, ignoreCase = true) }

  /** A rewards or statement credit in a card's export. It lowers the card like a payment, but no money left checking for it. */
  fun isCardCredit(text: String): Boolean = (profiles().cards.flatMap { it.creditDescriptors } + "STATEMENT CREDIT").any { text.contains(it, ignoreCase = true) }

  /** Money back that says so is no sign of the file going the other way. */
  private val saysRefund = Regex("""\b(?:REFUND(?:ED)?|RETURN(?:ED)?)\b""", RegexOption.IGNORE_CASE)

  /** How a payment is often cut short, read only in files whose columns say the direction. */
  private val shortPayment = Regex("""\b(?:PYMT|PMT)\b""", RegexOption.IGNORE_CASE)

  fun isReversal(text: String): Boolean = reversal.containsMatchIn(text)

  private const val BANK_ACCOUNT_EXPORT =
    "That looks like a bank account export, not a card's, so nothing was imported from it. If it's your checking account, put two of its column names in checking's csvHeaders in bank-profiles.json."

  private const val OTHER_WAY_ROUND =
    "Most amounts in that file look like money coming in, so I can't tell purchases from refunds. Nothing was imported from it."

  private val reversal = Regex("""\b(?:RETURN(?:ED)?|REVERS(?:AL|ED|E))\b""", RegexOption.IGNORE_CASE)

  /** The purchase date column's possible names, lower case: the card profiles' own, then the usual one. */
  internal fun dateHeaders(): List<String> =
    (profiles().cards.flatMap { it.csvDateHeaders }.map { it.trim().lowercase() }.filter { it.isNotEmpty() } + "transaction date").distinct()

  /** The restaurant names card issuers use, which RestaurantPurchases.IsBankRestaurant reads too. */
  private val categoryGroups: List<Pair<List<String>, List<String>>> = listOf(
    listOf("Groceries", "Grocery", "Grocery Stores", "Supermarkets", "Supermarket") to listOf("Groceries", "Grocery"),
    RestaurantPurchases.bankNames to listOf("Meals out", "Food", "Restaurants", "Eating out", "Dining"),
    listOf("Gas", "Gas Stations", "Gasoline", "Fuel") to listOf("Gas", "Fuel"),
    listOf("Travel", "Airlines", "Lodging", "Hotels") to listOf("Travel"),
    listOf("Merchandise", "Shopping", "Department Stores", "General Merchandise") to listOf("Shopping"),
    listOf("Entertainment") to listOf("Entertainment"),
  )

  /** A bank's category as the names it might go by here, best first, or null when it isn't one of the known groups. */
  fun suggestedCategories(bank: String?): List<String>? {
    val name = bank?.trim() ?: return null
    return categoryGroups.firstOrNull { (banks, _) -> banks.any { it.equals(name, ignoreCase = true) } }?.second
  }

  /** The rewards card profile's type column is how that card's exports differ from the other card's. */
  fun isTypeColumnExport(csv: String): Boolean = hasTypeColumn(headers(csv))

  private fun hasTypeColumn(headers: List<String>): Boolean = profiles().rewardsTypeColumn.trim().lowercase() in headers

  private fun headers(csv: String): List<String> = StatementShape.of(csv).headers

  private fun find(headers: List<String>, vararg names: String): Int = names.map { headers.indexOf(it) }.firstOrNull { it >= 0 } ?: -1

  /**
   * A card export's purchases, its payments and rewards credits, and how many rows couldn't be read. Throws
   * [StatementProblem] for an empty file or one without the columns. [dates] is what's known about which comes first in
   * the account's dates, and where what the file showed is put.
   */
  fun read(csv: String, today: LocalDate, dates: DateOrderKnown = DateOrderKnown()): CardExport {
    val shape = StatementShape.of(csv)
    if (shape.isEmpty) throw StatementProblem("That file is empty.")
    val headers = shape.headers
    val date = find(headers, *(dateHeaders() + "date").toTypedArray())
    val description = find(headers, "description", "name", "merchant")
    val amount = find(headers, "amount")
    val category = find(headers, "category")
    if (date < 0 || description < 0 || (amount < 0 && !shape.hasPair)) {
      throw StatementProblem("That CSV doesn't have date, description, and amount columns.")
    }
    // A running balance beside money out and money in is a bank account, where a deposit isn't a refund.
    if (shape.hasPair && headers.any { "balance" in it || "running bal" in it }) throw StatementProblem(BANK_ACCOUNT_EXPORT)

    val amounts = shape.amounts(StatementShape.Columns(date, description, amount), today, dates)
    val negativeIsSpending = amounts.bankSigned || hasTypeColumn(headers)
    val purchases = ArrayList<ImportedTransaction>()
    val payments = ArrayList<ImportedTransaction>()
    var unreadable = 0
    var paymentsAsPurchases = 0
    for (record in amounts.rows) {
      val read = StatementCsv.readRow(record, date, amounts.amount, description, today, amounts.order)
      when (read.kind) {
        StatementCsv.RowRead.Skip -> continue
        StatementCsv.RowRead.Unreadable -> {
          unreadable++
          continue
        }
        StatementCsv.RowRead.Transaction -> Unit
      }
      val cells = record.cells
      val text = cells[description].trim()
      val cents = StatementCsv.cents(read.value!!)
      val day = read.day!!

      // Payment wording only counts on money coming in, in the file's own sign convention. A payment sent back puts
      // the balance back up without being spending.
      val isCredit = if (negativeIsSpending) cents > 0 else cents < 0
      val paying = isNotSpending(text) || (amounts.bankSigned && shortPayment.containsMatchIn(text))
      if (paying && (isCredit || isReversal(text))) {
        payments += ImportedTransaction(day, text, if (isCredit) kotlin.math.abs(cents) else -kotlin.math.abs(cents))
        continue
      }
      if (paying) paymentsAsPurchases++
      val bank = if (category >= 0 && category < cells.size) cells[category].trim() else null
      purchases += ImportedTransaction(day, text, if (negativeIsSpending) -cents else cents, null, suggestedCategories(bank), RestaurantPurchases.isBankRestaurant(bank))
    }
    // Purchases are positive by here, whatever the file's way round. Mostly money coming in, or a payment that reads
    // as a purchase, says the file goes the other way, and every purchase would be taken for a refund.
    val comingIn = purchases.count { it.amountCents < 0 }
    val unexplained = purchases.count { it.amountCents < 0 && !saysRefund.containsMatchIn(it.description) }
    val goingOut = purchases.count { it.amountCents > 0 }
    if (!amounts.bankSigned && ((comingIn >= 3 && comingIn > 2 * goingOut) || (paymentsAsPurchases > 0 && unexplained > goingOut - paymentsAsPurchases))) {
      throw StatementProblem(OTHER_WAY_ROUND)
    }
    return CardExport(purchases, payments, unreadable)
  }
}

/**
 * Reads checking exports, as the checking profile describes them (the PC's CheckingImport). Only purchases and payment
 * app payments count as spending, so fees or a transfer doesn't land on a weekly cap.
 */
object CheckingExports {
  private fun profiles(): StatementProfiles = BankProfiles.current.statements

  /** The account checking rows are kept under, from the checking profile. */
  val checkingAccount: String get() = profiles().checkingName

  fun isChecking(csv: String): Boolean = hasHeaders(csv.split('\n')[0]) || hasHeaders(StatementShape.of(csv).headerLine)

  /** Whether a line has all the checking profile's column names. */
  internal fun hasHeaders(line: String): Boolean = profiles().checkingCsvHeaders.all { line.contains(it, ignoreCase = true) }

  /**
   * A checking export's rows, and how many couldn't be read (no date or amount), so those are counted. [dates] is what's
   * known about which comes first in checking's dates, and where what the file showed is put.
   */
  fun read(csv: String, today: LocalDate, dates: DateOrderKnown = DateOrderKnown()): Pair<List<CheckingRow>, Int> {
    val prefix = profiles().purchasePrefixPattern ?: throw StatementProblem(PATTERN_PROBLEM)
    profiles().referenceSuffixPattern ?: throw StatementProblem(PATTERN_PROBLEM)
    val shape = StatementShape.of(csv)
    val columns = shape.checkingColumns()
    val amounts = shape.amounts(columns, today, dates)
    val rows = ArrayList<CheckingRow>()
    var unreadable = 0
    for (record in amounts.rows) {
      // Totals and summary lines are passed over without counting as unreadable.
      val read = StatementCsv.readRow(record, columns.date, amounts.amount, columns.text, today, amounts.order)
      when (read.kind) {
        StatementCsv.RowRead.Transaction -> rows += classify(read.day!!, record.cells[columns.text].trim(), StatementCsv.cents(read.value!!), prefix)
        StatementCsv.RowRead.Unreadable -> unreadable++
        StatementCsv.RowRead.Skip -> Unit
      }
    }
    // With nothing going out and card purchases coming in, the file leaves the minus off what was spent.
    if (!amounts.bankSigned && rows.all { it.cents >= 0 } &&
      rows.count { it.cents > 0 && isPurchase(it.description, prefix) && !CardExports.isReversal(it.description) } >= 2
    ) {
      throw StatementProblem("Card purchases show as money coming in in that file, so I can't tell which way its amounts go. Nothing was imported from it.")
    }
    return rows to unreadable
  }

  /** A purchase's description without the purchase wording and reference number around the merchant. */
  fun purchaseTitle(description: String): String {
    val profiles = profiles()
    if (profiles.paymentAppMentions(description)) return profiles.paymentAppName
    val prefix = profiles.purchasePrefixPattern?.find(description)
    val rest = if (prefix != null && prefix.range.first == 0) description.substring(prefix.range.last + 1) else description
    return (profiles.referenceSuffixPattern?.replace(rest, "") ?: rest).trim()
  }

  /** Whether a checking row starts with the checking profile's purchase wording. */
  fun isPurchase(description: String, prefix: Regex? = profiles().purchasePrefixPattern): Boolean {
    val match = prefix?.find(description) ?: return false
    return match.range.first == 0 && match.value.isNotEmpty()
  }

  private fun classify(day: LocalDate, text: String, cents: Long, prefix: Regex): CheckingRow {
    val profiles = profiles()
    if (cents < 0) profiles.cardPaidBy(text)?.let { return CheckingRow(day, text, cents, CheckingKind.CardPayment, it.name) }
    // Money that came in from the payment app is never spending, even when its wording says PAYMENT.
    return if (!profiles.isPaymentAppMoney(text, cents) && (isPurchase(text, prefix) || profiles.isPaymentAppPayment(text))) CheckingRow(day, text, cents, CheckingKind.Spending)
    else CheckingRow(day, text, cents, CheckingKind.Other)
  }

  /** Said when a wording setting from the PC is a .NET pattern the phone can't use. */
  const val PATTERN_PROBLEM = "The checking wording in your bank profiles can't be read on this phone."
}
