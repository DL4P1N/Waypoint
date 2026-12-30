package io.github.dl4p1n.waypoint.core.calendar

/**
 * How much one calendar may hold, so a broken or hostile one can't freeze the app or fill the memory. Each is well
 * above any real school or work calendar that fits in the 10 MB a read may fetch. Reaching one is a failed read, which
 * keeps the events already stored. The PC's IcsLimits.cs has the same numbers.
 */
internal object IcsLimits {
  /** Characters in one line once its folds are joined. Long descriptions are a few thousand. */
  const val LINE_LENGTH = 1_000_000

  /** Lines in the file once folds are joined. A 10 MB calendar of ordinary lines has under 300,000. */
  const val LINES = 500_000

  /** Events in the file, in the window or not. Ten meetings every workday for 15 years is under 40,000. */
  const val EVENTS = 50_000

  /** Blocks open inside each other. A real one is three deep: the calendar, an event, its alarm. */
  const val DEPTH = 100

  /**
   * Work spent on repeats and occurrences, counted in steps: each date a rule tries, each RDATE and EXDATE, and each
   * occurrence kept ([OCCURRENCE_COST] and one for each of its event's lines). A calendar of 2,000 weekly meetings
   * takes under 3 million.
   */
  const val WORK = 10_000_000L

  const val OCCURRENCE_COST = 20

  /** Looking for a zone by a name that hasn't been met yet, which is slow when it isn't known. */
  const val ZONE_COST = 100L

  /** Reading a file's own rules for one, and comparing them with the zones that are known. */
  const val ZONE_RULES_COST = 5_000L

  /** Characters in all the occurrences together, since each repeat carries its event's whole text. */
  const val TEXT = 40_000_000L

  /** A longer title is cut here, not refused: matching its words takes time that grows with the square of its length. */
  const val TITLE_LENGTH = 1_000

  /** A longer zone name isn't looked up. Real ones are under 60. */
  const val ZONE_NAME = 255

  /** The unknown zones kept to show, each cut at [SHOWN_ZONE_NAME]. */
  const val SHOWN_ZONES = 10

  const val SHOWN_ZONE_NAME = 100

  /** [text] cut at [most] characters, never through the middle of one. */
  fun cut(text: String, most: Int): String =
    if (text.length <= most) text else text.substring(0, if (text[most - 1].isHighSurrogate()) most - 1 else most)
}

/**
 * A calendar that reached one of [IcsLimits]. The message is a reason that fits after "Couldn't read it at 10:42 AM:",
 * and never has the link or anything from the calendar in it.
 */
class CalendarTooBigException : IllegalArgumentException("it has more in it than Waypoint can read")
