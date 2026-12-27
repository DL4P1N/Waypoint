package io.github.dl4p1n.waypoint.core

/**
 * The iPhone keyboard's Smart Punctuation turns a typed ' into ’, " into “ or ”, and -- into —. The PC and Android
 * type them straight, so a title typed on the iPhone wasn't found by the same words typed anywhere else, and Markdown
 * typed in a note lost its marks. These put back what was typed.
 */
object SmartPunctuation {
  /** Curly quotes as the straight ones that were typed. The text keeps its length, so a caret stays where it is. */
  fun straightQuotes(text: String): String {
    if (text.none { it in '\u2018'..'\u201D' }) return text
    val straight = StringBuilder(text.length)
    for (c in text) straight.append(straightQuote(c))
    return straight.toString()
  }

  private fun straightQuote(c: Char): Char =
    when (c) {
      '\u2018', '\u2019' -> '\''
      '\u201C', '\u201D' -> '"'
      else -> c
    }

  /**
   * What the keyboard typed where Markdown or code has to stay as typed: [inserted] going in place of [replaced]. One
   * curly quote is its straight one, and a long dash put in place of a hyphen is the two hyphens that were typed.
   * Anything longer is a paste, and stays as it is.
   */
  fun asTyped(replaced: String, inserted: String): String =
    when {
      isDashes(replaced, inserted) -> "--"
      inserted.length == 1 -> straightQuote(inserted[0]).toString()
      else -> inserted
    }

  /** Whether the keyboard just turned two typed hyphens into a long dash. */
  fun isDashes(replaced: String, inserted: String): Boolean = inserted == "\u2014" && (replaced == "-" || replaced == "--")
}
