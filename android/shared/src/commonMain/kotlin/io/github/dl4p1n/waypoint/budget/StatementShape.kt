package io.github.dl4p1n.waypoint.budget

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * The shape of a bank or card CSV, as the PC's StatementShape: the line with the column names, what's between the
 * cells, and how the amounts are written. A file read wrongly is worse than one refused, so where the direction of an
 * amount, the order of a date or what a comma means can't be told, it's refused and the reason is said.
 */
internal class StatementShape private constructor(
  text: String,
  /** The column names' line and the lines about the account above it. */
  private val top: String,
  /** The line the column names are on, as written. */
  val headerLine: String,
  private val delimiter: Char,
) {
  /** Where the date, description and amount are. An [amount] of -1 is a column each for money out and money in. */
  data class Columns(val date: Int, val text: Int, val amount: Int)

  /** The rows with each amount in the [amount] column. [bankSigned] is set when the columns said the direction, so money out is negative. */
  data class Amounts(val rows: List<CsvRecord>, val amount: Int, val bankSigned: Boolean)

  val isEmpty: Boolean

  /** The column names, trimmed and lower case. */
  val headers: List<String>

  /** The records after the column names. */
  private val rows: List<CsvRecord>

  init {
    val records = StatementCsv.records(text, delimiter)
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
   * A checking export's columns. They're the first three unless the names say the amounts are elsewhere: a column
   * called Amount, or a column each for money out and money in.
   */
  fun checkingColumns(): Columns {
    val date = find(dateNames + CardExports.dateHeaders()).coerceAtLeast(0)
    val text = find(descriptionNames).let { if (it >= 0) it else 1 }
    val amount = headers.indexOf("amount")
    if (amount < 0 && hasPair) return Columns(date, text, -1)
    val third = headers.getOrElse(2) { "" }
    if (amount >= 0 && amount != 2 && "amount" !in third) return Columns(date, text, amount)
    if ("balance" in third || ("amount" !in third && notMoney.containsMatchIn(third)) || pairs.any { third == it.first || third == it.second }) throw StatementProblem(NO_AMOUNT_COLUMN)
    return Columns(0, 1, 2)
  }

  /** The rows with each amount in one column, after refusing a file that can't be read right. */
  fun amounts(columns: Columns, today: LocalDate): Amounts {
    val (date, text, amount) = columns
    val pair = if (amount < 0) findPair(headers) else null
    val dated = rows.filter { row -> !row.broken && cell(row, date).any { it in '0'..'9' } && !StatementCsv.isSummary(cell(row, text)) }
    assertDates(dated.map { cell(it, date) }, delimiter, today, top)
    val amountColumns = if (pair != null) listOf(pair.first, pair.second) else listOf(amount)
    if (dated.any { row -> amountColumns.any { centsComma.containsMatchIn(cell(row, it)) } }) throw StatementProblem(CENTS_COMMA)
    if (pair != null) {
      assertOneSign(dated, pair.first)
      assertOneSign(dated, pair.second)
      return appended { signed(it, date, pair.first, pair.second) }
    }
    val indicator = indicator(dated, date, text, amount) ?: return Amounts(rows, amount, false)
    return appended { row ->
      val value = cell(row, amount)
      if (isDebit(cell(row, indicator)) && value.isNotEmpty()) "-" + value.trim('+', '$', '£', ' ') else value
    }
  }

  private fun appended(value: (CsvRecord) -> String): Amounts {
    val width = maxOf(headers.size, rows.maxOfOrNull { it.cells.size } ?: 0)
    return Amounts(rows.map { row -> row.copy(cells = row.cells + List(width - row.cells.size) { "" } + value(row)) }, width, true)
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
    if (cell(row, date).none { it in '0'..'9' }) return ""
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

  private fun isDebit(cell: String) = cell.equals("debit", ignoreCase = true) || cell.equals("dr", ignoreCase = true)

  private fun isCredit(cell: String) = cell.equals("credit", ignoreCase = true) || cell.equals("cr", ignoreCase = true)

  /**
   * The column that says which way each amount goes, when the amounts have no sign of their own: every row says debit
   * or credit there, some say debit (or the column is named for the direction, since a column of only credits could be
   * a kind of card), and no amount is written as a minus.
   */
  private fun indicator(dated: List<CsvRecord>, date: Int, text: Int, amount: Int): Int? {
    val used = dated.filter { cell(it, amount).isNotEmpty() }
    if (used.isEmpty() || used.any { '-' in cell(it, amount) || '(' in cell(it, amount) }) return null
    return headers.indices.firstOrNull { column ->
      column != date && column != text && column != amount &&
        used.all { isDebit(cell(it, column)) || isCredit(cell(it, column)) } &&
        (headers[column] in directionNames || used.any { isDebit(cell(it, column)) })
    }
  }

  companion object {
    /** How far down the column names are looked for, past lines about the account. */
    private const val HEADER_SEARCH_LINES = 15

    private const val DAY_FIRST = "The dates in that file put the day first, and I read the month first, so nothing was imported from it."
    private const val UNCLEAR_DATES = "I can't tell whether the dates in that file put the day or the month first, so nothing was imported from it."
    private const val CENTS_COMMA = "The amounts in that file use a comma for the cents, which I can't read, so nothing was imported from it."
    private const val NO_AMOUNT_COLUMN = "I can't tell which column in that file holds the amounts, so nothing was imported from it."

    private val delimiters = charArrayOf(',', ';', '\t')
    private val dateNames = listOf("date", "posting date", "posted date", "transaction date", "posted")
    private val descriptionNames = listOf("description", "payee", "transaction details", "details", "name", "merchant", "memo")

    /** The names of a column that says which way each amount goes. */
    private val directionNames = listOf("direction", "debit/credit", "credit/debit", "dr/cr", "cr/dr", "transaction type")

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

    /** A comma with one or two digits to the end of the number, as in 12,34 or 1.234,56. */
    val centsComma = Regex(""",[0-9]{1,2}[^0-9.,]*$""")

    fun of(csv: String): StatementShape {
      val lines = csv.split('\n')
      // Column names that are known come first, then a line with the checking profile's own.
      for (known in listOf(true, false)) {
        for (at in 0 until minOf(lines.size, HEADER_SEARCH_LINES)) {
          for (delimiter in delimiters) {
            val cells = StatementCsv.cells(lines[at], delimiter)
            if (cells.size >= 3 && (if (known) isHeader(names(cells)) else CheckingExports.hasHeaders(lines[at]))) {
              return StatementShape(if (at == 0) csv else lines.drop(at).joinToString("\n"), lines.take(at + 1).joinToString("\n"), lines[at], delimiter)
            }
          }
        }
      }
      return StatementShape(csv, lines[0], lines[0], ',')
    }

    private fun names(cells: List<String>): List<String> = cells.map { it.trim().trim('\uFEFF').lowercase() }

    private fun isHeader(names: List<String>): Boolean {
      val cardDates = CardExports.dateHeaders()
      return names.any { it in dateNames || it in cardDates } && names.any { it in descriptionNames } &&
        ("amount" in names || findPair(names) != null)
    }

    private fun findPair(names: List<String>): Pair<Int, Int>? =
      pairs.map { names.indexOf(it.first) to names.indexOf(it.second) }.firstOrNull { it.first >= 0 && it.second >= 0 }

    /**
     * Refuses dates that put the day first, such as 31/12, since the ones before the 13th would read as other days.
     * Between semicolons, where the day often comes first, some date also has to show the month does. A file with no
     * number past 12 is read month first unless something shows the day is first ([showsDayFirst]), which is looked for
     * when [today] is given.
     */
    fun assertDates(cells: List<String>, delimiter: Char = ',', today: LocalDate? = null, top: String = "") {
      val numeric = ArrayList<MatchResult>()
      var monthShown = false
      for (cell in cells) {
        val match = numericDate.matchEntire(StatementCsv.withoutTime(cell)) ?: continue
        val first = match.groupValues[1].toInt()
        val second = match.groupValues[3].toInt()
        if (first in 13..31 && second <= 12) throw StatementProblem(DAY_FIRST)
        numeric += match
        if (second > 12) monthShown = true
      }
      if (delimiter == ';' && numeric.isNotEmpty() && !monthShown) throw StatementProblem(UNCLEAR_DATES)
      if (!monthShown && numeric.isNotEmpty() && today != null && showsDayFirst(numeric, today, top)) throw StatementProblem(DAY_FIRST)
    }

    /**
     * For dates that could be read either way: the file says the day is first ("DD/MM/YYYY") on or above its column
     * names, a date is still to come read month first and none is read day first, or three or more dates are in order
     * only when read day first.
     */
    private fun showsDayFirst(dates: List<MatchResult>, today: LocalDate, top: String): Boolean {
      if (saysDayFirst.containsMatchIn(top)) return true
      val monthFirst = ArrayList<LocalDate>()
      val dayFirst = ArrayList<LocalDate>()
      for (match in dates) {
        val year = match.groupValues[4].let { if (it.isEmpty()) "" else "/$it" }
        val one = StatementCsv.readDate(match.value, today) ?: continue
        val other = StatementCsv.readDate("${match.groupValues[3]}/${match.groupValues[1]}$year", today) ?: continue
        monthFirst += one
        dayFirst += other
      }
      fun toCome(day: LocalDate) = today.daysUntil(day) > StatementCsv.DAYS_AHEAD
      return (monthFirst.any(::toCome) && dayFirst.none(::toCome)) ||
        (monthFirst.distinct().size >= 3 && !inOrder(monthFirst) && inOrder(dayFirst))
    }

    /** Oldest first or newest first all the way down. */
    private fun inOrder(days: List<LocalDate>): Boolean = days == days.sorted() || days == days.sortedDescending()
  }
}
