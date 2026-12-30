package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.core.calendar.CalendarOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessCalendar
import io.github.dl4p1n.waypoint.core.calendar.SeriesRules
import io.github.dl4p1n.waypoint.core.calendar.TypeRule
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import io.github.dl4p1n.waypoint.core.calendar.WeeklySeries
import kotlinx.datetime.TimeZone

/**
 * One occurrence with the type the app uses, the guesser's top type, its confidence, where the type came from, and
 * whether a correction hides its series.
 */
data class TypedOccurrence(
  val occurrence: CalendarOccurrence,
  val type: EventType,
  val guess: EventType,
  val confidence: Int,
  val source: TypeSource,
  val hidden: Boolean = false,
)

/**
 * Gives every occurrence of one read its type, with the shared guesser (docs/design/general-calendar-plan.md 3): the
 * Android app's CalendarTyping, in shared code for the iPhone.
 *
 * One phone rule sits on top of the shared one: a work shift is never guessed. The user works from home and a shift
 * brings Time to leave, bedtime and the Work color, so an event only counts as a shift when the user says so: the
 * calendar is Usually Work shift, or a correction says it. A guessed shift becomes the calendar's Usually type, else
 * Event, and keeps "Shift" as its guess so Check these can show it.
 */
object CalendarTyping {
  fun type(
    read: List<CalendarOccurrence>,
    calendar: GuessCalendar,
    zone: TimeZone,
    guesser: EventGuesser,
    userRules: List<TypeRule> = emptyList(),
  ): List<TypedOccurrence> {
    val weekly = WeeklySeries.seenWeekly(read, zone) { guesser.titleStem(it) }
    val ruled = SeriesRules.ruled(userRules)
    val hiddenSeries = userRules.filter { it.hidden && it.scope == TypeRuleScope.Series }.map { it.key }.toSet()
    val hiddenTitles = userRules.filter { it.hidden && it.scope == TypeRuleScope.Title }.map { it.key }.toSet()
    return read.map { occurrence ->
      val guess = guesser.guess(occurrence.toGuessEvent(zone, occurrence.uid in weekly), calendar, userRules)
      val type =
        if (guess.type == EventType.Shift && guess.source == TypeSource.Guess && calendar.usually != EventType.Shift) {
          calendar.usually?.takeIf { it != EventType.Shift } ?: guesser.rules.fallback
        } else guess.type
      val hidden = SeriesRules.keyFor(occurrence.uid) { it in ruled } in hiddenSeries || guesser.titleStem(occurrence.summary) in hiddenTitles
      TypedOccurrence(occurrence, type, guess.guess, guess.confidence, guess.source, hidden)
    }
  }
}
