package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.money.Cents
import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.core.money.RoundingMode

/** A thing the user wants and its price, for the wait list. */
data class Want(val name: String, val cents: Long)

/**
 * "I want headphones for $80" as a purchase to park, read by the PC's rules (LocalCaptureExtras.ReadWant), with shared
 * cases in tests/vectors/want-capture.json. Money is never taken from a line that's only maybe about buying something,
 * so it has to be exactly this shape with a "$" price at the end, and anything such as "I want to ...", "but not", or
 * wanting to be paid is null and read as anything else is.
 */
object WantRules {
  private val want = Regex(
    """^i\s+want\s+(?!to\b)(?:(?:a|an|some)\s+)?([^$\r\n]+?)\s+for\s+\$\s?([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*[.!]?$""",
    RegexOption.IGNORE_CASE,
  )
  private val notAThing = Regex(
    """^(?:(?:this|that|these|those|one|something|anything)$|(?:it|him|her|you|us|them|me)\b)|\bto\s+(?!(?:the|a|an)\b)|""" +
      """\b(?:not|but|if|when|unless|because|paid|pay|money|refund|back|raise|budget|balance|limit|fund|savings|goal|""" +
      """cushion|remind|reminder|every|each|per|today|tonight|tomorrow)\b|[!?;]""",
    RegexOption.IGNORE_CASE,
  )

  /** What the line wants and its price, or null when it's for something else. */
  fun read(typed: String): Want? {
    val text = typed.trim()
    // Only a line short enough to be a title, as on the PC.
    if (CaptureTitle.shorten(text).second != null) return null
    val match = want.matchEntire(text) ?: return null
    val (what, amount) = match.destructured
    val cents = Cents.of(Decimal.parse(amount.replace(",", "")), RoundingMode.HALF_UP) ?: return null
    val name = what.trim()
    return if (cents <= 0 || notAThing.containsMatchIn(name) || name.none { it.isLetter() }) null else Want(name, cents)
  }
}
