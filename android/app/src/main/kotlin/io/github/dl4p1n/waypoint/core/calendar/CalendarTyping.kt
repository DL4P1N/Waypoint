package io.github.dl4p1n.waypoint.core.calendar

import java.time.ZoneId

/** One occurrence with the type the app uses, the guesser's top type, its confidence and where the type came from. */
data class TypedOccurrence(
  val occurrence: CalendarOccurrence,
  val type: EventType,
  val guess: EventType,
  val confidence: Int,
  val source: TypeSource,
)

/**
 * Gives every occurrence of one read its type, with the shared guesser (docs/general-calendar-plan.md 3).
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
    zone: ZoneId,
    guesser: EventGuesser,
    userRules: List<TypeRule> = emptyList(),
  ): List<TypedOccurrence> {
    val weekly = WeeklySeries.seenWeekly(read, zone) { guesser.titleStem(it) }
    return read.map { occurrence ->
      val guess = guesser.guess(occurrence.toGuessEvent(zone, occurrence.uid in weekly), calendar, userRules)
      val type =
        if (guess.type == EventType.Shift && guess.source == TypeSource.Guess && calendar.usually != EventType.Shift) {
          calendar.usually?.takeIf { it != EventType.Shift } ?: guesser.rules.fallback
        } else guess.type
      TypedOccurrence(occurrence, type, guess.guess, guess.confidence, guess.source)
    }
  }
}
