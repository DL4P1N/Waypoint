package io.github.dl4p1n.waypoint.core.calendar

/**
 * Which series rule counts for an event: its own, else the one for the series it was split from. Changing "this and
 * following events" in Google Calendar ends a series and starts another, whose UID is the old one with the new start in
 * it: `abc_R20270105T150000@google.com`. What the user said about the series goes on for the new part, until they say
 * something about that part itself. The PC's SeriesRules (CalendarTyping.cs) does the same.
 */
object SeriesRules {
  private val splitMark = Regex("_R[0-9]{8}(?:T[0-9]{6}Z?)?@")

  /** The UID a split-off part of a series came from, or null when it isn't one. */
  fun baseOf(uid: String): String? {
    if ("_R" !in uid) return null
    val whole = splitMark.replace(uid) { if (it.range.first == 0) it.value else "@" }
    return whole.takeIf { it.length < uid.length }
  }

  /** The key of the rule for an event with this UID, given which keys have a rule in use. */
  fun keyFor(uid: String, hasRule: (String) -> Boolean): String = if (hasRule(uid)) uid else baseOf(uid) ?: uid

  /** The series that have a rule of their own in [rules], which are the ones in use. */
  fun ruled(rules: List<TypeRule>): Set<String> = rules.filter { it.scope == TypeRuleScope.Series }.map { it.key }.toSet()
}
