package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * The shape of a bank or card CSV, as the PC's StatementShape: the line with the column names, what's between the
 * cells, and how the amounts are written. A file read wrongly is worse than one refused, so where the direction of an
 * amount, the order of a date or what a comma means can't be told, it's refused and the reason is said, or the person is
 * asked which way round the dates are.
 */
internal class StatementShape private constructor(
  lines: List<String>,
  /** The column names' line and the lines about the account above it. */
  private val top: String,
  /** The line the column names are on, as written. */
  val headerLine: String,
  private val delimiter: Char,
  /** Reads the file as it was read before, for the keys its rows were kept under then ([OldRead]). */
  private val old: Boolean,
) {
  /** Where the date, description and amount are. An [amount] of -1 is a column each for money out and money in. */
  data class Columns(val date: Int, val text: Int, val amount: Int)

  /**
   * The rows with each amount in the [amount] column, and which comes first in their dates. [bankSigned] is set when the
   * columns said the direction, so money out is negative. [dots] is set when the file's dots are between thousands, as
   * in 1.234 ([dotsAreThousands]).
   */
  data class Amounts(val rows: List<CsvRecord>, val amount: Int, val bankSigned: Boolean, val order: DateOrder, val dots: Boolean)

  val isEmpty: Boolean

  /** The column names, trimmed and lower case. */
  val headers: List<String>

  /** The records after the column names. */
  val rows: List<CsvRecord>

  init {
    val records = StatementCsv.records(lines, delimiter)
    isEmpty = records.isEmpty()
    headers = if (isEmpty) emptyList() else names(records[0].cells)
    rows = records.drop(1)
  }

  fun find(names: List<String>): Int = names.map { headers.indexOf(it) }.firstOrNull { it >= 0 } ?: -1

  val hasPair: Boolean get() = findPair(headers) != null

  /** Every cell of the columns named for a date, or of the first column when none is. */
  fun dateCells(): List<String> {
    val names = dateNames + CardExports.dateHeaders()
    val columns = headers.indices.filter { headers[it] in names }.ifEmpty { listOf(0) }
    return rows.flatMap { row -> columns.map { cell(row, it) } }
  }

  /**
   * A checking export's date, description and amount columns, by their names: a column called Amount, or a column each
   * for money out and money in. A file that names none of them has them first, second and third.
   */
  fun checkingColumns(): Columns {
    val date = find(dateNames + CardExports.dateHeaders()).coerceAtLeast(0)
    val text = find(descriptionNames).let { if (it >= 0) it else 1 }
    val amount = headers.indexOf("amount")
    if (amount < 0 && hasPair) return Columns(date, text, -1)
    val third = headers.getOrElse(2) { "" }
    if (old) {
      // Before, a third column with amount in its name was taken with the first two, whatever the names said.
      if (amount >= 0 && amount != 2 && "amount" !in third) return Columns(date, text, amount)
    } else if (amount >= 0) {
      return Columns(date, text, amount)
    }
    if ("balance" in third || ("amount" !in third && notMoney.containsMatchIn(third)) || pairs.any { third == it.first || third == it.second } ||
      (!old && (date == 2 || text == 2))
    ) throw StatementProblem(NO_AMOUNT_COLUMN)
    return if (old) Columns(0, 1, 2) else Columns(date, text, 2)
  }

  /**
   * The rows with each amount in one column, after refusing a file that can't be read right. [card] says the file is a
   * card's, where a payment is money in.
   */
  fun amounts(columns: Columns, today: LocalDate, known: DateOrderKnown, card: Boolean = false): Amounts {
    val (date, text, amount) = columns
    val pair = if (amount < 0) findPair(headers) else null
    val dated = rows.filter { row -> !row.broken && cell(row, date).any { it in '0'..'9' } && !StatementCsv.isSummary(cell(row, text)) }
    val order = orderOf(dated.map { cell(it, date) }, delimiter, today, top, known)
    val amountColumns = if (pair != null) listOf(pair.first, pair.second) else listOf(amount)
    val written = dated.flatMap { row -> amountColumns.map { cell(row, it) } }.filter { it.isNotEmpty() }
    if (written.any { centsComma.containsMatchIn(it) }) throw StatementProblem(CENTS_COMMA)
    val dots = !old && dotsAreThousands(written)
    if (pair != null) {
      assertOneSign(dated, pair.first)
      assertOneSign(dated, pair.second)
      return appended(order, dots) { signed(it, date, pair.first, pair.second) }
    }
    val indicator = indicator(dated, date, text, amount, card) ?: return Amounts(rows, amount, false, order, dots)
    return appended(order, dots) { row ->
      val value = cell(row, amount)
      if (isOut(cell(row, indicator)) && value.isNotEmpty()) "-" + value.trim('+', '$', '£', ' ') else value
    }
  }

  private fun appended(order: DateOrder, dots: Boolean, value: (CsvRecord) -> String): Amounts {
    val width = maxOf(headers.size, rows.maxOfOrNull { it.cells.size } ?: 0)
    return Amounts(rows.map { row -> row.copy(cells = row.cells + List(width - row.cells.size) { "" } + value(row)) }, width, true, order, dots)
  }

  private fun cell(row: CsvRecord, column: Int): String = row.cells.getOrNull(column)?.trim() ?: ""

  /** A column for money out or in may write its amounts with a minus or without, but not both. */
  private fun assertOneSign(dated: List<CsvRecord>, column: Int) {
    val signs = dated.map { StatementCsv.readAmount(cell(it, column))?.signum() ?: 0 }
    if (signs.any { it > 0 } && signs.any { it < 0 }) {
      val name = headers[column].split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.uppercaseChar() } }
      throw StatementProblem("The $name column in that file has both plus and minus amounts, so I can't tell which way they go. Nothing was imported from it.")
    }
  }

  /** One signed amount from the money out and money in columns: "" for no money, "?" when it can't be told. */
  private fun signed(row: CsvRecord, date: Int, outColumn: Int, inColumn: Int): String {
    val moneyOut = cell(row, outColumn)
    val moneyIn = cell(row, inColumn)
    if (old && cell(row, date).none { it in '0'..'9' }) return ""
    val left = if (moneyOut.isEmpty()) 0 else StatementCsv.readAmount(moneyOut)?.signum() ?: return "?"
    val came = if (moneyIn.isEmpty()) 0 else StatementCsv.readAmount(moneyIn)?.signum() ?: return "?"
    if (left != 0 && came != 0) return "?"
    val signs = charArrayOf('-', '+', '(', ')', '$', '£', ' ')
    return when {
      left != 0 -> "-" + moneyOut.trim(*signs)
      came != 0 -> moneyIn.trim(*signs)
      else -> ""
    }
  }

  /** Whether a direction column's cell says money out. Before, only debit and credit were known. */
  private fun isOut(cell: String) =
    if (old) cell.equals("debit", ignoreCase = true) || cell.equals("dr", ignoreCase = true) else cell.lowercase() in outWords

  private fun isIn(cell: String, card: Boolean) =
    if (old) cell.equals("credit", ignoreCase = true) || cell.equals("cr", ignoreCase = true)
    else cell.lowercase().let { it in inWords || (card && it in cardInWords) }

  /**
   * The column that says which way each amount goes, when the amounts have no sign of their own: every row says so
   * there in a word that's known (debit or credit, withdrawal or deposit, check, sale and the like), some say money
   * out (or the column is named for the direction, since a column of only credits could be a kind of card), and no
   * amount is written as a minus. A column named for the direction that says money out for some rows and nothing
   * that's known for others would leave those read as money in, so that file is refused.
   */
  private fun indicator(dated: List<CsvRecord>, date: Int, text: Int, amount: Int, card: Boolean): Int? {
    val used = dated.filter { cell(it, amount).isNotEmpty() }
    if (used.isEmpty() || used.any { '-' in cell(it, amount) || '(' in cell(it, amount) }) return null
    // A column called Type could say the kind of card on every row, so it only counts when some row says money out.
    val named = if (old) directionNames else directionNames + laterDirectionNames
    val typed = named + "type" + BankProfiles.current.statements.rewardsTypeColumn.trim().lowercase()
    fun says(row: CsvRecord, column: Int) = isOut(cell(row, column)) || isIn(cell(row, column), card)
    val columns = headers.indices.filter { it != date && it != text && it != amount }
    columns.firstOrNull { column -> used.all { says(it, column) } && (headers[column] in named || used.any { isOut(cell(it, column)) }) }?.let { return it }
    val partly = if (old) null else columns.firstOrNull { column -> headers[column] in typed && used.any { isOut(cell(it, column)) } && !used.all { says(it, column) } }
    if (partly != null) {
      throw StatementProblem("The ${titleCase(headers[partly])} column in that file says which way some amounts go and not others, so I can't tell them all. Nothing was imported from it.")
    }
    return null
  }

  /** A column's name with each word's first letter a capital, as the PC's ToTitleCase writes one that's all lower case. */
  private fun titleCase(name: String): String = buildString(name.length) {
    var start = true
    for (character in name) {
      append(if (start && character.isLetter()) character.uppercaseChar() else character)
      start = !character.isLetter() && character != '\''
    }
  }

  companion object {
    /** How far down the column names are looked for, past lines about the account. */
    private const val HEADER_SEARCH_LINES = 15

    private const val UNCLEAR_DATES = "I can't tell whether the dates in that file put the day or the month first, so nothing was imported from it."
    private const val CENTS_COMMA = "The amounts in that file use a comma for the cents, which I can't read, so nothing was imported from it."
    private const val NO_AMOUNT_COLUMN = "I can't tell which column in that file holds the amounts, so nothing was imported from it."
    private const val DOTS_UNCLEAR = "I can't tell whether the dots in that file's amounts mark thousands or cents, so nothing was imported from it."

    private val delimiters = charArrayOf(',', ';', '\t')
    private val dateNames = listOf("date", "posting date", "posted date", "transaction date", "posted")
    private val descriptionNames = listOf("description", "payee", "narrative", "transaction details", "details", "name", "merchant", "memo")

    /** The names of a column that says which way each amount goes. */
    private val directionNames = listOf("direction", "debit/credit", "credit/debit", "dr/cr", "cr/dr", "transaction type")

    /** More of them, known since. */
    private val laterDirectionNames = listOf("credit debit indicator", "debit credit indicator", "indicator")

    /** What such a column says for money out, lower case. */
    private val outWords = setOf("debit", "dr", "withdrawal", "check", "cheque", "purchase", "sale", "charge", "fee", "money out", "paid out", "out")

    /** What it says for money in. */
    private val inWords = setOf("credit", "cr", "deposit", "refund", "money in", "paid in", "in")

    /** What it says for money in on a card, where a payment pays the card. In a bank account a payment could go either way. */
    private val cardInWords = setOf("payment", "return")

    /** A running balance column, which a bank account's export has. */
    fun isBalance(header: String): Boolean = "balance" in header || "running bal" in header || "running total" in header

    /** A whole amount with dots between its thousands, as in 1.234 or 12.345.678. */
    val dotGroups = Regex("""^[^0-9.,]*[1-9][0-9]{0,2}(?:\.[0-9]{3})+[^0-9.,]*$""")

    /**
     * Whether the dots in a file's amounts are between thousands, as in 1.234 for one thousand two hundred and
     * thirty-four. They are when every amount with a dot is written in threes that way and something shows it's no
     * decimal point: an amount with two dots, or one with no dot at all. An amount such as 12.50 or 0.500 shows the dot
     * is a decimal point. A file whose every amount could be either is refused.
     */
    private fun dotsAreThousands(written: List<String>): Boolean {
      if (written.none { dotGroups.matches(it) } || written.any { '.' in it && !dotGroups.matches(it) }) return false
      if (written.any { cell -> cell.count { it == '.' } > 1 || ('.' !in cell && cell.any { it in '0'..'9' }) }) return true
      throw StatementProblem(DOTS_UNCLEAR)
    }

    /** A column whose name says it holds something other than money, such as a reference number. */
    private val notMoney = Regex("""\b(?:ref|reference|number|no|id|code|type|category|check)\b|#""")

    /** The names of a column for money out and the column for money in beside it. */
    private val pairs = listOf(
      "debit" to "credit", "debits" to "credits", "debit amount" to "credit amount", "withdrawal" to "deposit",
      "withdrawals" to "deposits", "money out" to "money in", "paid out" to "paid in",
    )

    /** A date of numbers that doesn't start with the year. */
    private val numericDate = Regex("""^([0-9]{1,2})([/.-])([0-9]{1,2})(?:\2([0-9]{2,4}))?$""")

    private val saysDayFirst = Regex("""(?<![a-z])dd *[/.-] *mm(?: *[/.-] *(?:yy){1,2})?(?![a-z])""", RegexOption.IGNORE_CASE)

    /** "MM/DD/YYYY", and not the end of "YYYY-MM-DD". */
    private val saysMonthFirst = Regex("""(?<![a-z])(?<!y[/.-])mm *[/.-] *dd(?: *[/.-] *(?:yy){1,2})?(?![a-z])""", RegexOption.IGNORE_CASE)

    /** A comma with one or two digits to the end of the number, as in 12,34 or 1.234,56. */
    val centsComma = Regex(""",[0-9]{1,2}[^0-9.,]*$""")

    /** [old] reads the file as it was read before: lines end only at a line feed, and the rules that changed since are the old ones. */
    fun of(csv: String, old: Boolean = false): StatementShape {
      val lines = if (old) csv.split('\n') else StatementText.lines(csv)
      // Column names that are known come first, then a line with the checking profile's own.
      for (known in listOf(true, false)) {
        for (at in 0 until minOf(lines.size, HEADER_SEARCH_LINES)) {
          for (delimiter in delimiters) {
            val cells = StatementCsv.cells(lines[at], delimiter)
            if (cells.size >= 3 && (if (known) isHeader(names(cells)) else CheckingExports.hasHeaders(lines[at]))) {
              return StatementShape(lines.drop(at), lines.take(at + 1).joinToString("\n"), lines[at], delimiter, old)
            }
          }
        }
      }
      return StatementShape(lines, lines[0], lines[0], ',', old)
    }

    private fun names(cells: List<String>): List<String> = cells.map { it.trim().trim('\uFEFF').lowercase() }

    private fun isHeader(names: List<String>): Boolean {
      val cardDates = CardExports.dateHeaders()
      return names.any { it in dateNames || it in cardDates } && names.any { it in descriptionNames } &&
        ("amount" in names || findPair(names) != null)
    }

    private fun findPair(names: List<String>): Pair<Int, Int>? =
      pairs.map { names.indexOf(it.first) to names.indexOf(it.second) }.firstOrNull { it.first >= 0 && it.second >= 0 }

    /** A date of numbers read each way, and as written. */
    private class BothWays(val text: String, val monthFirst: LocalDate, val dayFirst: LocalDate)

    /**
     * Which comes first in a file's dates. What the file shows itself always counts: a number past 12, "DD/MM/YYYY" or
     * "MM/DD/YYYY" on or above its column names, or a date still to come one way and none the other. When it shows
     * nothing, it's the order known for the account, then the month in a region that writes it first, except between
     * semicolons, where the day often comes first. Three or more dates in order only the other way speak against that,
     * but by chance they could be, so the file isn't read on either. What's left is asked about ([DateOrderUnclear]), or
     * refused where the region writes the month first.
     */
    fun orderOf(cells: List<String>, delimiter: Char, today: LocalDate, top: String, known: DateOrderKnown): DateOrder {
      val numeric = ArrayList<MatchResult>()
      var dayShown = false
      var monthShown = false
      for (cell in cells) {
        val match = numericDate.matchEntire(StatementCsv.withoutTime(cell)) ?: continue
        val first = match.groupValues[1].toInt()
        val second = match.groupValues[3].toInt()
        if (first in 13..31 && second <= 12) dayShown = true
        if (first <= 12 && second in 13..31) monthShown = true
        numeric += match
      }
      if ((dayShown && monthShown) || (dayShown && known.remembered != DateOrder.DayFirst && mayStartWithYear(numeric, today))) throw StatementProblem(UNCLEAR_DATES)
      if (dayShown || monthShown) return settle(known, if (dayShown) DateOrder.DayFirst else DateOrder.MonthFirst)

      val dates = numeric.mapNotNull { match ->
        val one = StatementCsv.readDate(match.value, today) ?: return@mapNotNull null
        val other = StatementCsv.readDate(match.value, today, DateOrder.DayFirst) ?: return@mapNotNull null
        BothWays(match.value, one, other)
      }
      // Dates like 03/03 are the same day either way, so a file of only those says nothing and needs nothing.
      val example = dates.firstOrNull { it.monthFirst != it.dayFirst } ?: return DateOrder.MonthFirst

      val monthFirst = dates.map { it.monthFirst }
      val dayFirst = dates.map { it.dayFirst }
      (stated(top) ?: onlyOneIsPast(monthFirst, dayFirst, today) ?: known.answer)?.let { return settle(known, it) }

      val assumed = known.remembered ?: DateOrder.MonthFirst.takeIf { known.monthFirstRegion && delimiter != ';' }
      if (assumed != null && (onlyOneInOrder(monthFirst, dayFirst) ?: assumed) == assumed) return assumed
      if (known.monthFirstRegion) throw StatementProblem(UNCLEAR_DATES)
      throw DateOrderUnclear(example.text, example.dayFirst, example.monthFirst)
    }

    private fun settle(known: DateOrderKnown, order: DateOrder): DateOrder {
      known.settled = order
      return order
    }

    /** The order one of two signs points to, or null when neither or both do. */
    private fun only(dayFirst: Boolean, monthFirst: Boolean): DateOrder? =
      if (dayFirst == monthFirst) null else if (dayFirst) DateOrder.DayFirst else DateOrder.MonthFirst

    /** The order the file says in words, such as "DD/MM/YYYY". */
    private fun stated(top: String): DateOrder? = only(dayFirst = saysDayFirst.containsMatchIn(top), monthFirst = saysMonthFirst.containsMatchIn(top))

    /** A statement tells what has happened, so the way with a date still to come isn't it when the other has none. */
    private fun onlyOneIsPast(monthFirst: List<LocalDate>, dayFirst: List<LocalDate>, today: LocalDate): DateOrder? {
      fun isPast(days: List<LocalDate>) = days.none { today.daysUntil(it) > StatementCsv.DAYS_AHEAD }
      return only(dayFirst = isPast(dayFirst), monthFirst = isPast(monthFirst))
    }

    /** The way in which three or more dates are in order, when they're only in order one way. */
    private fun onlyOneInOrder(monthFirst: List<LocalDate>, dayFirst: List<LocalDate>): DateOrder? =
      if (monthFirst.distinct().size < 3) null else only(dayFirst = inOrder(dayFirst), monthFirst = inOrder(monthFirst))

    /**
     * Whether dates such as 26-03-01 could put the year first: a year of two digits, and first numbers that are one
     * year of the last ten, or two in a row. Read as days they'd be of another year, so they aren't.
     */
    private fun mayStartWithYear(dates: List<MatchResult>, today: LocalDate): Boolean {
      val firsts = dates.map { it.groupValues[1].toInt() }
      val year = today.year % 100
      return dates.all { it.groupValues[4].length == 2 } && firsts.max() <= year && firsts.min() >= year - 10 && firsts.max() - firsts.min() <= 1
    }

    /** A date of numbers with its first two swapped, so one with the day first reads month first. Any other is left as it is. */
    fun swapped(text: String): String {
      val match = numericDate.matchEntire(text) ?: return text
      val (first, _, second, year) = match.destructured
      return if (year.isEmpty()) "$second/$first" else "$second/$first/$year"
    }

    /** Oldest first or newest first all the way down. */
    private fun inOrder(days: List<LocalDate>): Boolean = days == days.sorted() || days == days.sortedDescending()
  }
}
