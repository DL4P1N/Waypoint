package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import kotlinx.datetime.LocalDateTime

/** A To do line that goes on a list instead: which list, and what to put on it. [buying] is a "buy milk" line. */
data class ListCapture(val list: String, val entries: List<String>, val buying: Boolean = false)

/**
 * Sends a quick capture to a list by fixed rules, on both phones, where the PC's sorter does it with Claude. The PC
 * reads "add ... to ..." by the same rules with AI off, with shared cases in tests/vectors/list-capture.json. Only
 * lines that can't mean anything else go:
 * - "add sunscreen to packing", "add milk to my shopping list": the list has to be Shopping or one that exists, so
 *   "add notes to the report" stays on To do.
 * - "buy milk": the PC keeps it a shopping item. Only a plain line goes, with no day, time, repeat or reminder in it
 *   and not long enough to be cut, so "buy a gift by friday" stays on To do with its date.
 * Several things can be given with commas: "add milk, eggs, and bread to shopping". "and" alone doesn't split, so
 * "mac and cheese" stays one thing.
 */
object ListCaptureRules {
  private val addTo = Regex("""^add\s+(.+?)[.!]?$""", RegexOption.IGNORE_CASE)
  private val to = Regex("""\s+to\s+""", RegexOption.IGNORE_CASE)
  private val buy = Regex("""^buy\s+(.+?)[.!]?$""", RegexOption.IGNORE_CASE)

  /** What the line puts on a list, or null when it's for To do. [lists] are the user's own lists' names. */
  fun read(typed: String, lists: List<String>, now: LocalDateTime): ListCapture? {
    val line = typed.trim().replace(Regex("""\s+"""), " ")
    addTo.matchEntire(line)?.let { match ->
      // The last "to" that names a list, so "add a trip to the lake to packing" goes on Packing.
      val rest = match.groupValues[1]
      for (at in to.findAll(rest).toList().asReversed()) {
        val target = Lists.cleanName(rest.substring(at.range.last + 1))
        val list = if (Lists.isShopping(target)) Lists.SHOPPING else lists.firstOrNull { Lists.same(it, target) }
        val entries = split(rest.substring(0, at.range.first))
        if (list != null && entries.isNotEmpty()) return ListCapture(list, entries)
      }
    }
    buy.matchEntire(line)?.let { match ->
      val plain = (QuickCapture.parse(line, now) as? CaptureResult.Added)?.capture
      val isPlain =
        plain != null && plain.kind == ItemKind.Task && plain.date == null && plain.time == null && plain.recurrence == null &&
          plain.repeatMinutes == null && plain.body == null
      val entries = split(match.groupValues[1])
      if (isPlain && entries.isNotEmpty()) return ListCapture(Lists.SHOPPING, entries, buying = true)
    }
    return null
  }

  /** "milk, eggs, and bread" is three things. Without commas it's one. */
  private fun split(text: String): List<String> =
    text.split(',').map { it.trim().removePrefix("and ").removePrefix("And ").trim() }.filter { it.isNotEmpty() }
}
