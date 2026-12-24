package io.github.dl4p1n.waypoint.budget

/** What an amount typed into a money box reads as; see [TypedMoney.read]. */
sealed interface TypedAmount {
  /** One reading. [text] is the amount with a point before the cents and no thousands marks ("1250.50"). */
  data class Clear(val text: String) : TypedAmount

  /**
   * Two readings, and nothing to tell them apart: "1,250" or "1.250" is one thousand two hundred and fifty where the
   * mark groups thousands, and one and a quarter where it's the decimal mark. [thousands] and [decimal] are the two,
   * written as [Clear.text] is.
   */
  data class Unclear(val thousands: String, val decimal: String) : TypedAmount

  /** Not an amount. */
  data object Bad : TypedAmount
}

/**
 * Reads a money box on the phones before the PC's ParseCents gets it. A phone whose region writes decimals with a
 * comma has a number pad with "," and no ".", and ParseCents drops every comma as a thousands mark, so "12,50" was
 * saved as $1,250.00. Here a comma or a point can be either mark, told apart by where it stands, and an amount that
 * could be read two ways is asked about ([question]) rather than guessed.
 */
object TypedMoney {
  /**
   * [text] as an amount. With both marks, the last one is the decimal mark and the other groups thousands
   * ("1,250.50", "1.250,50"). A mark typed more than once groups thousands ("1,250,000"). One mark with one, two or
   * more than three digits after it is the decimal mark ("12,5", "12,50", "1,2345"), and so is one after a lone 0 or
   * nothing ("0,250", ",5") or after more than three digits ("1234,567"). One mark with exactly three digits after
   * it and one to three before is [TypedAmount.Unclear]. Thousands that aren't in threes are [TypedAmount.Bad].
   */
  fun read(text: String): TypedAmount {
    val typed = strip(text)
    if (typed.isEmpty() || typed.any { it !in '0'..'9' && it != ',' && it != '.' } || typed.none { it in '0'..'9' }) return TypedAmount.Bad
    val commas = typed.count { it == ',' }
    val points = typed.count { it == '.' }
    if (commas == 0 && points == 0) return TypedAmount.Clear(typed)
    if (commas > 0 && points > 0) {
      val decimalMark = if (typed.lastIndexOf(',') > typed.lastIndexOf('.')) ',' else '.'
      if (typed.count { it == decimalMark } != 1) return TypedAmount.Bad
      val whole = grouped(typed.substringBefore(decimalMark), if (decimalMark == ',') '.' else ',') ?: return TypedAmount.Bad
      return TypedAmount.Clear(whole + "." + typed.substringAfter(decimalMark))
    }
    val mark = if (commas > 0) ',' else '.'
    if (commas + points > 1) return grouped(typed, mark)?.let { TypedAmount.Clear(it) } ?: TypedAmount.Bad
    val before = typed.substringBefore(mark)
    val after = typed.substringAfter(mark)
    val couldGroup = after.length == 3 && before.length in 1..3 && !before.startsWith("0")
    return if (couldGroup) TypedAmount.Unclear(thousands = before + after, decimal = before + "." + after) else TypedAmount.Clear(before + "." + after)
  }

  /**
   * The amount in cents when [text] has one reading, by [parse] (the PC's ParseCents: rounding and the largest amount
   * are its). Null when it isn't an amount, and when it could be two: say [question] then, and save nothing.
   */
  fun cents(text: String, parse: (String) -> Long? = BudgetOps::parseCents): Long? =
    when (val amount = read(text)) {
      is TypedAmount.Clear -> parse(amount.text)
      is TypedAmount.Unclear -> null
      TypedAmount.Bad -> null
    }

  /**
   * What to ask when [text] could be two amounts, or null when it couldn't: "1,250" could be $1,250.00 or $1.25. Type
   * it as 1250 or 1,25. Both ways to type it use only the mark that was typed, so a pad with no point can type them.
   */
  fun question(text: String, parse: (String) -> Long? = BudgetOps::parseCents): String? {
    val amount = read(text) as? TypedAmount.Unclear ?: return null
    val typed = strip(text)
    val small = parse(amount.decimal) ?: return null
    val large = parse(amount.thousands) ?: return null
    val mark = if (',' in typed) ',' else '.'
    val smallTyped = (small / 100).toString() + mark + (small % 100).toString().padStart(2, '0')
    return "\"" + typed + "\" could be " + BudgetText.money(large) + " or " + BudgetText.money(small) + ". Type it as " + amount.thousands + " or " + smallTyped + "."
  }

  /** What a form says about a money box it can't save: [question] when the amount could be two, or the usual [example]. */
  fun problem(text: String, example: String = BudgetOps.BAD_MONEY, parse: (String) -> Long? = BudgetOps::parseCents): String =
    question(text, parse) ?: example

  /** What was typed, without the spaces around it or a dollar sign. */
  private fun strip(text: String): String = text.trim().replace("$", "")

  /** The digits of a number whose thousands are split by [mark], or null when they aren't in threes after the first group. */
  private fun grouped(text: String, mark: Char): String? {
    val groups = text.split(mark)
    if (groups.first().length !in 1..3 || groups.drop(1).any { it.length != 3 }) return null
    return groups.joinToString("")
  }
}
