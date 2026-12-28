package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.core.CaptureTitle
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.atDay
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.lengthOfMonth
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.core.time.plusMonths
import io.github.dl4p1n.waypoint.core.time.plusWeeks
import io.github.dl4p1n.waypoint.core.time.plusYears
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.YearMonth
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.yearMonth

/** What quick capture made of a line. The Android app maps it to its java.time Capture and Item. */
data class Capture(
  val kind: ItemKind,
  val title: String,
  val body: String? = null,
  val date: LocalDate? = null,
  val time: LocalTime? = null,
  val recurrence: Recurrence? = null,
  val repeatMinutes: Int? = null,
) {
  /** "Added Call the bank to To do, with no date". */
  val confirmation: String get() = CaptureWords.added(kind, title, date, time, recurrence)
}

sealed interface CaptureResult {
  data object Empty : CaptureResult

  /** [more] is what to say besides the confirmation, from [QuickCapture.parseWhole]. */
  data class Added(val capture: Capture, val more: String? = null) : CaptureResult

  /** Something looked like a date or time but couldn't be one. Nothing is added, and the text stays to fix. */
  data class Hint(val message: String) : CaptureResult
}

/**
 * Reads a typed line the plain way, on the phone, with no AI, shared by both phones. On the PC Claude reads captures;
 * this follows the same rules with fixed patterns:
 * - Dates: today, tonight, tomorrow, the day after tomorrow, weekday names (the next one, or this one when it's
 *   today), "next friday", "friday the 20th", "on the 15th", "in 3 days", "in 2 weeks", "a week from friday", "friday next week", 11/14, 11/14/2026, 2026-11-14, "Nov 14"
 *   and "14 November". "Nov 14-15" is its first day, since an item holds one. Christmas, christmas eve, new year's eve and
 *   day, halloween, thanksgiving and valentine's day are read too. A short day name (fri, sat, sun, wed) counts after on, for, due, by, this or next, or when
 *   only a time follows it ("dentist fri 3pm"). It doesn't count alone, or after words like the, a, we or get, so
 *   "lie in the sun", "the day we wed" and "sun" keep their words, as do "study for SAT" and "shop for sun hat".
 * - Times: 3pm, 3:30 pm, 15:30, noon, midnight, "at 4" (the next sensible 4 o'clock), "in 20 minutes", "in 2 hours".
 *   Morning, afternoon, evening or night after a day settles which half a bare hour is in ("saturday night at 9"), and
 *   so does the thing itself ("morning run at 7", "night shift at 10"). 1, 2 or 3 at night is after midnight, so it's
 *   the next day's date.
 *   A range ("2-3pm", "9am to 5pm", "2:30-4") is its first time, since an item holds no end.
 *   Two bare numbers are one after "from" with a day ("from 2 to 3 tomorrow"), or beside a part of the day ("7-9 tonight").
 * - Repeats: daily, weekly, biweekly, monthly (but not "weekly report", which is a name), every day, every monday, every 2 weeks, every other week, every other friday,
 *   "1st of each month".
 *   They make a Reminder on its next date. A repeat holds one day of the week, so "every monday and wednesday" and
 *   "every weekday" give a hint instead of dropping a day.
 *   Two days of the week side by side ("gym mon wed fri at 7am", "monday or tuesday") give a hint too, and so does a day
 *   of the week that isn't the date beside it ("wednesday nov 3"). "If friday works" is asked about, so its words stay.
 * - "remind me" and "don't forget to" make a Reminder; "keep reminding me" also repeats every 30 minutes until it's done.
 *   "Thanks" or "please" at the end, and "todo:" at the start, are left out of the title.
 * - "due", "by", "by eod" or "before" before a date makes a Deadline, or a Reminder after "remind me", and "exam" or "midterm" with a date makes an Exam when
 *   it's the exam itself, not "study for chem exam", "midterm grade" or "eye exam". "Isn't due friday" is no deadline, and
 *   the words stay.
 * A date is never made up: with no date words there's no date, except a time alone, which means today, or
 * tomorrow once that time has passed. A time beside a day that can't be read ("next week at noon") gives a hint, and so do
 * an hour that could be either half of the day ("tonight at 4") and a change to something else ("move dentist to 3pm").
 */
object QuickCapture {
  private const val FULL_DAYS =
    "monday|tuesday|wednesday|thursday|friday|saturday|sunday" +
      "|wednsday|wendsday|wensday|wedneday|thurday|thrusday|tuseday|tusday|teusday|saterday|satuday|satruday|firday" +
      "|thursay|thursdy|thurdsay|tuesay|tuesdy|wedensday|wednessday|wendesday|mondy|monady|fridy|friady|saturdy|sundy"
  private const val SHORT_DAYS = "mon|tues|tue|weds|wed|thurs|thur|thu|fri|sat|sun"

  /** Tomorrow, its short forms, and the ways it's often misspelt ("tommorow", "tomarrow", "tmw"). */
  private const val TOMORROW = "tomorrow|to?m+[aor]{0,7}w|tom+or+o|tmr|2mor+ow?|2moro|2mrw"
  private const val MONTHS =
    "january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec"
  private const val ORDINALS = "first|second|third|fourth|fifth|last|1st|2nd|3rd|4th|5th"
  private const val NUMBERS = "\\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"

  /** The holidays the parser can date. */
  private const val HOLIDAYS =
    """(?:christmas|xmas)(?:\s+(?:eve|day))?|new\s+year['\u2019]?s?\s+(?:eve|day)|halloween|thanksgiving(?:\s+day)?|valentine['\u2019]?s?\s+day"""

  /** What can follow "two weeks from": a day that's always read. */
  private const val DAY_AHEAD = """(?:(?:(?:this|next|on)\s+)?(?:$FULL_DAYS|$SHORT_DAYS|today|$TOMORROW)\b(?!['\u2019])|the\s+\d{1,2}(?:st|nd|rd|th)\b|\d{1,2}/\d{1,2}\b|\d{4}-\d{1,2}-\d{1,2}\b|(?:$MONTHS)\.?\s+\d|(?:$HOLIDAYS)(?=\s*(?:$|[,.;:!?)]|\d|(?:at|by|with|for|in)\b)))"""

  /** "due friday", "by 11/14", "on monday", "for tomorrow", "starting 11/12". Due and by make it a deadline. */
  private const val LEAD = """(?:\b(due|by)\s+(?:(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+)?(?:on\s+)?|\b(?:on|for|starting|from)\s+)?"""

  /** Marks where a day was taken out of the line, so the words right beside it can still be told apart. */
  private const val DAY_GAP = "\u0001"

  /** Marks where a time was taken out. */
  private const val TIME_GAP = "\u0002"

  /** What a part of the day before it says the time of: "morning run", "night bible study". */
  private const val PART_THINGS =
    "run|jog|walk|hike|ride|swim|workout|gym|yoga|stretch|shift|class|lecture|lab|seminar|practice|rehearsal|meeting|standup|call|service|mass|prayers?|meditation|routine|session|study|nap|coffee|snack|meds|medicine|medication|pills?|vitamins?|feeding|flight|train|drive|commute|show|game|movie|market|duty|chores|appointment|party|dinner|supper"

  /** A date with no year that's this far behind means next year's, as on the PC. */
  private const val PAST_DAYS_BEFORE_NEXT_YEAR = 30L

  /** The same for a line that says when something is due, which is seldom a day already gone. */
  private const val PAST_DUE_DAYS_BEFORE_NEXT_YEAR = 14L

  private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

  /** Marks where "isn't due friday" was taken out, until the title is made. */
  private const val DENIED_GAP = "\u0003"

  /**
   * Marks where "daily" was taken out of "my daily pill", until the title is made. It's white space to every pattern, so
   * the words beside it read as if they were next to each other, and nobody types it.
   */
  private const val NAME_GAP = "\u000C"

  /** A day or a time said not to be the one something is due. */
  private const val DENIED_DAY =
    """(?:(?:on|by)\s+)?(?:(?:(?:this|next)\s+)?(?:$FULL_DAYS|$SHORT_DAYS|today|tonight|$TOMORROW)\b(?!['\u2019])|the\s+\d{1,2}(?:st|nd|rd|th)\b|\d{1,2}/\d{1,2}(?:/\d{2,4})?\b|\d{4}-\d{1,2}-\d{1,2}\b|(?:$MONTHS)\.?\s+\d{1,2}(?:st|nd|rd|th)?\b(?:,?\s+\d{4}\b)?|(?:this|next)\s+(?:week|month)\b|in\s+(?:$NUMBERS)\s+(?:days?|weeks?)\b|(?:$HOLIDAYS)\b)"""
  private const val DENIED_TIME = """(?:(?:at|by)\s+(?:noon|midnight|\d{1,2}(?::\d{2})?(?:\s*[ap]\.?\s?m\b\.?)?)|\d{1,2}(?::\d{2})?\s*[ap]\.?\s?m\b\.?)"""

  /** "isn't due until friday" and "isn't due friday, it's due monday" say when it is due after all. */
  private val dueAfterAll =
    rx(
      """\s+(is|are)(?:n['\u2019]?t|\s+not|\s+no\s+longer)\s+(?:(?:actually|really|even)\s+)?due\s+(?:(?:until|till|til)\s+|$DENIED_DAY(?:\s+$DENIED_TIME)?(?:\s*[,;.]\s*|\s+)(?:(?:but\s+)?(?:it['\u2019]?s|it\s+is)\s+(?:(?:actually|now)\s+)?|but\s+)(?:due\s+)?(?:(?:on|by)\s+)?)(?=$DAY_AHEAD)"""
    )

  /** "The rent isn't due friday" gives no deadline, so its words are left as they are. */
  private val notDue =
    rx(
      """\b(?:if|whether)\s+(?:$DENIED_DAY|$DENIED_TIME)(?=\s+(?:works?|is|still|would|will|suits?|fits?|was)\b)|\b(?:(?:is|are|was|were)n['\u2019]?t|not|never|no\s+longer|nothing(?:['\u2019]s|\s+is)?|won['\u2019]?t\s+be)\s+(?:(?:actually|really|even|yet|all)\s+)?due\b(?:\s+(?:$DENIED_DAY(?:\s+$DENIED_TIME)?|$DENIED_TIME(?:\s+$DENIED_DAY)?))?"""
    )

  /** "due dec 1", but not "due to", which gives a reason. */
  private val saysDue = rx("""\bdue\b(?!\s+to\b)""")

  /** "was due", "past due" and "overdue" are about a day already gone, and so is money spent or paid. */
  private val dueInThePast = rx("""\b(?:(?:was|were|been|past|over)[\s-]+(?:\w+\s+)?due|overdue|spent|paid)\b""")

  private val keepReminding = rx("""\b(?:and\s+)?keep\s+reminding(?:\s+me)?(?:\s+(?:until|till|til)\s+(?:it'?s\s+|i'?m\s+)?done)?\b""")

  /** "Can you remind me to", with the hello before it, is said to Waypoint. */
  private val remindMe = rx("""(?:^[\s,]*(?:(?:hey|hi|hello|ok|okay|oh|so|um|uh|also|and|waypoint)[\s,.!]+)+)?(?:\b(?:can|could|would|will)\s+(?:you|u)\s+)?(?:\b(?:please|pls|just|also)\s+)*\bremind\s+me(?:\s+(?:to|about|that))?\b|^\s*reminder\s*:?\s+|^\s*(?:(?:please|pls)\s+)?(?:don['\u2019]?t|do\s+not)\s+(?:let\s+me\s+)?forget(?:\s+(?:to|about|that))?\b""")

  /** "every monday and wednesday", "every mon, wed", "every weekday", "every weekend": more days than a repeat holds. */
  private val everyDays =
    rx(
      """\b(?:every|each)\s+(?:(?:$FULL_DAYS|$SHORT_DAYS)s?\.?(?:\s*[,/&+]\s*(?:and\s+)?|\s+and\s+)(?:(?:every|each|on)\s+)?(?:$FULL_DAYS|$SHORT_DAYS)s?\b|week\s?days?\b|weekends?\b)"""
    )

  /** "the first monday of each month", "last friday in december": a day a repeat can't hold and the parser can't work out. */
  private val weekdayOfMonth =
    rx(
      """\b(every\s+|each\s+)?(?:$ORDINALS)\s+(?:$FULL_DAYS|$SHORT_DAYS)s?\s+(?:(?:of\s+)?(each\s+month|every\s+month|monthly)|(?:of|in)\s+(?:(?:the|this|next)\s+month|(?:$MONTHS)))\b"""
    )
  private val everyNthWeekday =
    rx(
      """\b(?:every|each)\s+(?:first|third|fourth|fifth|last|1st|3rd|4th|5th)\s+(?:$FULL_DAYS|$SHORT_DAYS)\b|\b(?:monthly|(?:every|each)\s+month)\s+on\s+the\s+(?:$ORDINALS)\s+(?:$FULL_DAYS|$SHORT_DAYS)\b"""
    )

  /** A repeat left unread ("every year", "every 4 hours", "every christmas") and days that repeat ("tuesdays"). */
  private val unreadRepeat =
    rx(
      """\b(?:every|each)\s+(?:$HOLIDAYS)\b|\b(?:every|each)\s+(?:(?:$NUMBERS|few|couple|of|other|single|second|third|half|\d{1,2}(?:st|nd|rd|th))\s+){0,3}(?:minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?|quarter|semester)\b(?!['\u2019])"""
    )
  /** "practice from 4 to 6": a range of bare numbers is no time without a day, but it's still when. */
  private val bareHours = rx("""\bfrom\s+\d{1,2}(?::\d{2})?(?:\s*[-\u2013]\s*|\s+(?:to|until|till|til)\s+)\d{1,2}(?::\d{2})?\b""")
  private val pluralWeekday = rx("""\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s\b""")

  private val everyN =
    rx("""\b(?:every|each)\s+(\d{1,2}|other|second|2nd|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+(day|week|month)s?\b""")
  private val everyWeekday = rx("""\b(?:every|each)\s+(?:(other|second|2nd)\s+)?($FULL_DAYS|$SHORT_DAYS)s?\b""")
  private val nthOfMonth = rx("""\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?(?:each|every)\s+month\b""")

  /** What makes the number a day: "the", "on", "of" or an ending, since "pay 25 every month" is an amount. */
  private val saysDayOfMonth = rx("""^(?:on|the)\b|\d(?:st|nd|rd|th)\b|\bof\b""")
  private val monthOnNth = rx("""\b(?:(?:every|each)\s+month|monthly)\s+on\s+the\s+(\d{1,2})(?:st|nd|rd|th)?\b""")
  private val everyUnit = rx("""\b(?:every|each)\s+(day|morning|afternoon|evening|night|week|month)\b""")
  private val adverb = rx("""\b(daily|nightly|weekly|monthly|bi-?weekly)\b""")

  /** What can follow "weekly" when it says how often. Any other word is what's weekly: "weekly report". */
  private val afterAdverb = rx("""^\s*(?:$|[@,.;:!?)&]|\d{1,2}(?:[:.]\d{2})?\s*(?:[ap]\.?\s?m\b|[:\u2013-]\d)|(?:and|or)\b(?!\s+(?:daily|weekly|monthly|nightly|yearly)\b)|(?:at|on|by|in|with|to|for|but|until|till|before|after|starting|from|when|while|if|around|about|during|via|as|noon|midday|midnight|today|tonight|$TOMORROW|next|this|the|an?|my|our|your|his|her|their|$FULL_DAYS|$SHORT_DAYS)\b)""")

  private val inHalfHour = rx("""\bin\s+half\s+an\s+hour\b""")
  private val inSpan = rx("""\bin\s+($NUMBERS)\s+(minutes?|mins?|hours?|hrs?|days?|weeks?)\b""")
  /** "two weeks from today", "a week from friday", "2 days before 12/10": counted from the day after it. */
  private val spanFromDay = rx("""\b($NUMBERS|a\s+couple(?:\s+of)?|the)\s+(days?|weeks?|months?|years?)\s+(?:from|after|(before))\s+(?=$DAY_AHEAD)""")
  private val vagueSpanFromDay = rx("""\b(?:few|several|some)\s+(?:days|weeks|months|years)\s+(?:from|after|before)\s+(?=$DAY_AHEAD|now\b)""")
  private val endsInRange = rx("""\d\s*(?:[-\u2013\u2014]|to|or)\s*$""")

  /** "friday in two weeks" and "in 2 weeks on friday": that weekday, so many weeks on. */
  private val weekdayInWeeks =
    rx(
      """\b($FULL_DAYS|$SHORT_DAYS)\s+(?=in\s+(?:$NUMBERS)\s+weeks?\b)|\bin\s+(?:$NUMBERS)\s+weeks?\s+(?:on\s+)?($FULL_DAYS|$SHORT_DAYS)\b(?!['\u2019])"""
    )
  private val spanFromNow = rx("""\b(?:in\s+)?($NUMBERS|a\s+couple(?:\s+of)?)\s+(minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?)\s+from\s+(?:now|today)\b(?!['\u2019])""")

  /** "for two weeks from monday" is how long it lasts, but "set for two weeks from monday" is when. */
  private val lastsFor = rx("""\b(?:for|take)\s+$""")
  private val setFor = rx("""\b(?:set|scheduled|booked|planned)\s+for\s+$""")

  /** "next week" beside a weekday moves it to that week, unless it's what the line is about ("plan next week on friday"). */
  private val weekBesideDay = rx("""(?:\bof\s+)?(?:\b(next\s+week)|\b(?:the\s+)?(week\s+after\s+next)|\b(this\s+week))\b(?!['\u2019])""")
  private val endsAtDay = rx("""$DAY_GAP(?:\s+(?:morning|afternoon|evening|night))?[\s,$TIME_GAP]*$""")
  private val startsAtDay = rx("""^[\s,$TIME_GAP]*$DAY_GAP""")
  private val weekAsTopic = rx("""\b(?:plan|plans|planning|prep|prepare|review|discuss|schedule|about|outline|organi[sz]e|pack|ready)(?:\s+for)?(?:\s+(?:the|my|our))?\s+$""")
  private val endsInFor = rx("""\bfor\s+$""")

  private val dayAfterTomorrow = rx("""$LEAD\b(?:the\s+)?day\s+after\s+(?:$TOMORROW)\b""")

  /** "christmas eve" and "on thanksgiving", with the weekday and the year if they're said too. */
  private val holiday = rx("""$LEAD\b($HOLIDAYS)\b(?!['\u2019])(?:,?\s+(?:on\s+)?($FULL_DAYS|$SHORT_DAYS)\b)?(?:,?\s+(20\d{2})\b)?""")

  /** What comes after a holiday when it's still the day: "christmas eve dinner", but not "christmas eve pajamas". */
  private val holidayEvent = rx("""^\s+(?:dinner|lunch|brunch|breakfast|supper|party|mass|service|church|parade|fireworks|concert)\b""")
  private val notOnHoliday = rx("""\b(?:for|before|after|until|till|since|like|than|near|around|happy|merry|every|each)\s+(?:the\s+)?$""")
  private val goesOn = rx("""^\s*(?:in|with|for|if|because|and)\b""")
  private val weekdayBefore = rx("""\b($FULL_DAYS|$SHORT_DAYS),?\s+(?=$DAY_GAP)""")
  private val anotherDay = rx("""\b(?:$FULL_DAYS|$SHORT_DAYS|today|tonight|$TOMORROW|(?:$MONTHS)\.?\s+\d{1,2})\b|\d/\d""")

  /** A holiday left in a line with a time: one that can't be dated ("easter at 4"), or one that may be another day ("christmas party at 8"). */
  private val unreadHoliday = rx("""\b(?:$HOLIDAYS|new\s+year['\u2019]?s|easter(?:\s+(?:sunday|monday))?|good\s+friday|black\s+friday|cyber\s+monday|(?:mother|father|president|veteran)s?['\u2019]?s?\s+day|(?:labor|memorial|mlk|columbus|independence|earth|election)\s+day|st\.?\s+patrick['\u2019]?s\s+day|juneteenth)\b(?!['\u2019])(?:,?\s+20\d{2}\b)?""")
  private val endsInHolidayFor = rx("""\bfor\s+(?:the\s+)?$""")

  /** An errand for a holiday is done before it: "shop for christmas at 3". */
  private val errand = rx("""^\s*(?:buy|get|shop|shopping|order|pick|wrap|pack|plan|prep|prepare|make|bake|cook|call|email|text|ask|clean|decorate|find|look|write|print|return|drop|mail|send)\b""")
  private val namedFriday = rx("""\b(?:good|black|cyber|easter)\s+$""")

  // What makes a day of the week part of a name, which a date beside it leaves alone: "black friday 11/27", "taco tuesday 11/10".
  private val namedDay = rx("""\b(?:good|black|cyber|easter|palm|ash|fat|shrove|pancake|maundy|holy|giving|super\s+bowl|taco)\s+$""")

  private val todayWord = rx("""$LEAD\b(today|tonight|tonite|2nite)\b(?!['\u2019]s\b)""")
  private val tomorrowWord = rx("""$LEAD\b($TOMORROW)\b(?!['\u2019]s\b)""")
  private val iso = rx("""$LEAD\b(\d{4})-(\d{1,2})-(\d{1,2})\b""")
  private val slashed = rx("""$LEAD\b(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?\b""")

  /** What shows that "1/2" is an amount: a measure after it, a part of something, a verb that takes an amount, or a whole number before it. */
  private val measureNext =
    rx(
      """^\s*-?\s*(?:cups?|lbs?|pounds?|oz|ounces?|gallons?|gal|quarts?|qts?|pints?|tsps?|teaspoons?|tbsps?|tablespoons?|inch(?:es)?|miles?|mi|yards?|feet|foot|ft|cm|mm|kg|grams?|liters?|acres?|dozen)\b"""
    )
  private val partNext = rx("""^\s*(?:of|off|hours?|hrs?|days?|price|full|done|way|size|marathon|sheets?|bags?|box(?:es)?|bottles?|packs?|sticks?|loaf)\b""")
  private val takesAmount = rx("""\b(?:buy|get|add|use|eat|cut|mix|drink|pour|grab|need|only|about|nearly|almost)\s+$""")
  private val wholeNumberLast = rx("""\s\d{1,3}\s+$""")
  private val endsInAt = rx("""\bat\s+$""")
  private val endsInTake = rx("""\btake\s+$""")
  private val leadsToDay = rx("""^(?:due|on|from|starting)\b""")

  /** The end of "nov 14-15", "nov 28 to dec 2" or "11/14-11/16", once its first day has been taken out. */
  private val daysTo = rx("""$DAY_GAP (?:(\s*)[-\u2013\u2014]\s*|\s*(?:to|through|thru|until|till)\s+)(?:($MONTHS)\.?\s+(\d{1,2})(?:st|nd|rd|th)?|(\d{1,2})/(\d{1,2})(?:/\d{2,4})?|(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTHS)|(\d{1,2})(?:st|nd|rd|th)?)\b(?:,?\s+(\d{4})\b)?(?!\s*(?:[:./-]\d|[ap]\.?\s?m\b))""")
  private val isoTo = rx("""$DAY_GAP\s*(?:[-\u2013\u2014]|\b(?:to|through|thru|until|till)\b)\s*\d{4}-\d{1,2}-\d{1,2}\b""")

  /** The start of "14-15 november", once the 15th has been taken out. */
  private val daysFrom = rx("""(?:\b(due|by)\s+(?:the\s+)?)?\b(\d{1,2})(?:st|nd|rd|th)?(?:[-\u2013\u2014]|\s+(?:to|through|thru)\s+)\s*$DAY_GAP""")
  private val rangeCanEnd = rx("""^\s*(?:$|$DAY_GAP|[,.;:!?)]|(?:with|at(?!\s+\d)|in|on|for|because|if|and)\b)""")

  private val monthDay = rx("""$LEAD\b($MONTHS)\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:,?\s+(\d{4})\b)?""")
  private val dayMonth = rx("""$LEAD(?:\bthe\s+)?\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTHS)\b(?:,?\s+(\d{4})\b)?""")

  /** "friday the 20th": the coming 20th, which has to be that day. */
  private val weekdayNth = rx("""$LEAD\b($FULL_DAYS|$SHORT_DAYS)\.?,?\s+the\s+(\d{1,2})(?:st|nd|rd|th)?\b""")

  /** "on the 15th" and "due the 15th", and "the 15th" when a time comes with it, with nothing after that makes it something else. */
  private val nthDay = rx("""$LEAD(?:\b(the)\s+)(\d{1,2})(?:st|nd|rd|th)\b""")
  private val dayCanEnd = rx("""^\s*(?:$|$TIME_GAP|[,.;:!?)]|\d{1,2}(?:[:.]\d{2})?\s*(?:[ap]\.?\s?m\b|[:\u2013-]\d)|(?:at|by|from|between|around|until|till|with|for|in|if|because|noon|midday|midnight|morning|afternoon|evening|night|and(?!\s+(?:the\s+)?\d))\b)""")
  private val weekday = rx("""$LEAD\b(?:(this|next|nxt)\s+)?($FULL_DAYS)\b(?!['\u2019]s\b)""")

  /** "today's reading" and "friday's quiz": the day says which one, so it stays in the title. */
  private val todaysThing = rx("""\b(today|tonight)['\u2019]s\b""")
  private val daysThing = rx("""\b(?:$TOMORROW|$FULL_DAYS)['\u2019]s\b""")
  private val doesThing = rx("""\b(?:for|about|of|finish|do|read|review|plan|print|start|pack|write|prep|prepare|check|cook|buy|edit|send|study|submit|make)(?:\s+(?:the|my|our))?\s+$""")
  private val shortWeekdayLed = rx("""(?:\b(due|by)\s+(?:(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+)?(?:on\s+)?|\b(?:on|for)\s+|\b(this|next|nxt)\s+)\b($SHORT_DAYS)\b(?!['\u2019]s\b)\.?""")
  private val shortWeekdayPart = rx("""\b($SHORT_DAYS)\.?(?=\s+(?:morning|afternoon|evening|night|(?:of\s+)?next\s+week)\b)""")
  private val shortWeekdayAtTime = rx("""\b($SHORT_DAYS)\.?(?=[\s,]+$TIME_GAP)""")

  /** "office hours thurs 3-4": a short day name before two numbers that end the line. */
  private val shortWeekdayAtRange = rx("""\b($SHORT_DAYS)\.?(?=\s+\d{1,2}(?::\d{2})?\s*[-\u2013]\s*\d{1,2}(?::\d{2})?\s*$)""")

  /** Another day of the week right beside the one read: "mon wed fri", "tues and thurs", "monday or tuesday". */
  private val dayBeforeDay = rx("""\b($FULL_DAYS|$SHORT_DAYS)s?\.?\s*(?:[,&/+]|(-|\u2013|\b(?:or|to|through|thru)\b)|\band\b)?\s*(?:on\s+)?$DAY_GAP""")
  private val dayAfterDay = rx("""$DAY_GAP\s*(?:(?:morning|afternoon|evening|night)\s*)?(?:[,&/+]|(-|\u2013|\b(?:or|to|through|thru)\b)|\band\b)?\s*(?:on\s+)?($FULL_DAYS|$SHORT_DAYS)\b(?!['\u2019])""")

  /** "sat" in small letters right before the day, after a word for taking the test, is the test: "study for sat friday". */
  private val satTestBeforeDay = rx("""\b(?:(?:study|studying|prep|prepare|practice|register|registering|sign\s+up)\s+for|take|taking|retake|retaking)\s+sat\s+(?:on\s+)?$DAY_GAP$""")

  /** "by eod" and "end of day" with no day said are today. */
  private val endOfDay = rx("""(?:\b(by|due)\s+)?\b(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\b""")

  /** The same beside a day, where it says nothing more: "by friday eod", "eod friday". */
  private val endOfThatDay = rx("""\b(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+(?=$DAY_GAP)|($DAY_GAP)\s*(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\b""")

  /** "the monday after next", which could be either of two Mondays. */
  private val dayAfterNext = rx("""$DAY_GAP\s*after\s+next\b""")

  /** "before friday" is due by then. */
  private val beforeDay = rx("""\bbefore\s+(?=$DAY_GAP)""")

  /** What's in the morning whatever the hour: "wake up at 6". */
  private val morningThing = rx("""^\s*(?:wake(?:\s+up)?|get\s+up|alarm|sunrise)\b""")

  /** "todo: clean desk" names the list, not the thing. */
  private val todoLead = rx("""^\s*(?:(?:to-?do|task)\s*:\s*|(?:please|pls)[\s,]+(?!remind\b))(?=\S)""")
  private val emptyBrackets = rx("""\s*[(\[]\s*[)\]]""")
  private val shortWeekdayLast = rx("""\b($SHORT_DAYS)\.?[\s,$TIME_GAP]*$""")

  /** What comes before SAT the test ("study for SAT", "take SAT 8am"), and after a "for sat" or "for sun" that isn't a day ("for sun hat"). */
  private val testNext = rx("""\b(?:take|taking|retake|retaking|pass|book|for|about|study|studying|prep|practice|schedule|on|my)\s+$""")
  private val workNext = rx("""\b(?:work|working|focus|focusing|early|late)\s+$""")
  private val satOrSunThing =
    rx(
      """^\s*(?:prep|tests?|exam|scores?|tutor|tutoring|practice|words|math|registration|class|course|vocab|hat|hats|cream|screen|protection|lotion|block|exposure|damage|care|salutations?|dress|shade|glasses|umbrella|visor|lamp|room|burn)\b"""
    )
  private val weekNext = rx("""^\s*(?:next|this)\b""")

  /** Words that make the short day name after them a noun or a verb: "the sun", "we sat", "get wed". */
  private val notADayAfter = rx("""\b(?:the|a|an|my|our|your|his|her|their|its|i|we|you|he|she|they|be|get|got|getting|newly)\s*$""")

  /**
   * A range such as "2-3pm", "9am to 5pm", "from 2 to 3pm" or "2:30-4", which starts at its first time. Two bare
  * numbers ("2-3 pages", "9-5 shift") are no time: one side needs am, pm, noon or minutes.
   */
  private val timeRange =
    rx(
      """(?:\b(from|between)\s+|\b(?:at|by)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(\s*[-\u2013\u2014]\s*|\s+(?:to|until|till|til|and)\s+)(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(?![a-z0-9])(?![:/.\u2013\u2014-]\d)"""
    )

  /** Words that take the number after them, so "chapters 2-3pm" and "room 2 - 3pm" aren't ranges. The second kind only counts before a spaced dash. */
  private val numbersLabel = rx("""\b(?:chapters?|ch|pages?|pgs?|pp|problems?|questions?|verses?|steps?|versions?|hw|homework|assignments?|gate|apt|units?|no|numbers?)\.?\s+$""")
  private val numberLabel = rx("""\b(?:room|rm|lab|quiz|exam|midterm|test|paper|essay|project|part|section|sec|week|module|lesson|lecture|level|grade|floor|bus|route|platform|track|flight|building|suite|phase|round|game|episode|season|day|group|team|draft|item|task|act|set)\.?\s+$""")

  /** "move it from 2 to 3pm" is a change of time, and in "bring 2 to 3pm meeting" the 2 is a count. */
  private val movesTime = rx("""^\s*(?:please\s+)?(?:move|reschedule|change|push|postpone|switch|bump)\b""")

  /** "move dentist to 3pm", "reschedule it from friday to monday": something already there gets a new day or time. */
  private val movesIt = rx("""^[\s$DAY_GAP$TIME_GAP]*(?:(?:to|and|please)\s+)*(?:move|reschedule|change|push|postpone|switch|bump)\b""")
  private val movesTo = rx("""\b(?:to|until|till)\s+[$DAY_GAP$TIME_GAP]|[$DAY_GAP$TIME_GAP]\s*(?:to|until|till)\s+(?:\d{1,2}(?::\d{2})?\s*(?:[ap]\.?\s?m\b\.?\s*)?(?:$|[/$DAY_GAP$TIME_GAP])|(?:noon|midday|midnight|next|today|tonight|$TOMORROW|$FULL_DAYS|$SHORT_DAYS|$MONTHS)\b)|\bfrom\s+\d{1,2}(?::\d{2})?\s+to\s+\d{1,2}(?::\d{2})?\s*(?:$|[$DAY_GAP$TIME_GAP])""")
  private val countsNext = rx("""\b(?:add|bring|invite|send|give|drop|assign)\s+$""")

  /** What two bare numbers count or name in "read 7-9 tonight", "rows 7-9" and "raise it from 2 to 3", so they aren't hours. */
  private val takesNumbers = rx("""\b(?:read|reread|skim|do|finish|solve|answer|review|cover|watch|play|print|memorize|buy|get|need|score|scored|won|lost|add|bring|invite|send|give|drop|assign|rows?|seats?|lanes?|aisles?|ages?|episodes?|eps?|levels?|songs?|tracks?|lines?|items?|tasks?|exercises?|reps?|sets?|sections|parts|modules|lessons|lectures|weeks|rooms|games|scenes|acts|slides|figures|tables|labs|quizzes)\.?\s+$""")
  private val changesAmount = rx("""^\s*(?:please\s+)?(?:raise|lower|increase|decrease|reduce|cut|drop|turn|go|count|update|adjust|edit|convert|bring|taper|move|reschedule|change|push|postpone|switch|bump)\b|\b(?:ages?|grades?|size)\s*$""")
  private val shortDayNext = rx("""\b($SHORT_DAYS)\.?\s+$""")

  /** The part of the day a thing is in, when that's its name: "morning run", "evening bible study", "movie night". */
  private val partOfThing = rx("""\b(morning|evening|night)\s+(?:[a-z'\u2019-]+\s+)?(?:$PART_THINGS)(?=\s*(?:$|[,$DAY_GAP$TIME_GAP]|(?:with|at|in|for|and)\b))""")
  private val partFirstThing = rx("""^[\s,$DAY_GAP$TIME_GAP]*(?:(?:the|my|our|a|an)\s+)?(morning|evening|night)\s+(?!(?:lights?|stand|cream|guard|glory|gown|dress|owl|person|mode|notes?|before|after|of|and|or|to|in|at|with|on|for)\b)[a-z'\u2019-]+(?=\s*(?:$|[,$DAY_GAP$TIME_GAP]|(?:with|at|in|for|and)\b))""")
  private val thingNight = rx("""\b(?:game|movie|film|date|trivia|poker|quiz|bingo|karaoke|family|girls|guys|taco|pizza|opening|craft)\s+(night)(?=\s*(?:$|[,$DAY_GAP$TIME_GAP]|(?:with|at|in)\b))""")
  private val isBreakfast = rx("""^\s*(?:(?:have|eat|make|cook|get|grab)\s+)?(?:(?:a|the|my|our|team|family|work|birthday)\s+)*breakfast(?=\s*(?:$|[,$DAY_GAP$TIME_GAP]|(?:with|at|in|and)\b))""")
  private val aboutThing = rx("""\b(?:for|about|before|after|until|till|from|during|of|good|last)\s+(?:(?:the|my|our|a|an|his|her|their)\s+)?(?:[a-z]+['\u2019]s\s+)?$""")
  private val goesFor = rx("""\b(?:go|going|went|out|head|heading|leave)\s+for\s+(?:(?:the|my|our|a|an)\s+)?$""")

  private val timeWord = rx("""(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(noon|midday|midnight)\b""")
  private val timeHalf = rx("""(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(\d{1,2})(?:[:.](\d{2}))?\s*([ap])\.?\s?m\b\.?""")
  private val timeColon = rx("""(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(\d{1,2}):(\d{2})\b""")
  private val timeAt = rx("""(?:\bat\s+(?:(?:around|about)\s+)?|@\s*)(\d{1,2})(?:\s*o'?clock)?\b(?![:/.-]?\d)(?!\s*(?:%|st\b|nd\b|rd\b|th\b))""")
  private val period = rx("""\b(?:in\s+the\s+(morning|afternoon|evening)|at\s+(night))\b""")

  /** The part of the day right after a day that was taken out ("saturday night"), or "this evening" with a time. */
  private val partAfterDay = rx("""$DAY_GAP[\s$TIME_GAP]+(morning|afternoon|evening|night)\b(?!['\u2019])""")
  private val partFirst = rx("""^\s*$DAY_GAP\s+(?:morning|afternoon|evening|night)\b""")
  private val toNext = rx("""^\s+to\b""")
  private val nothingAfter = rx("""^[\s,.;:!?)$DAY_GAP$TIME_GAP]*$""")
  private val thisPart = rx("""\bthis\s+(morning|afternoon|evening)\b(?!['\u2019])""")

  /**
   * Words for a day the parser can't read, left in a line that has a time. The time must not make it today then:
   * "lunch next week at noon", "dentist on the 15th of next month at 3".
   */
  private val unreadNth = rx("""\b((?:on|by|due|for|from|starting)\s+)?the\s+\d{1,2}(?:st|nd|rd|th)\b""")
  private val nthOfThings = rx("""^\s*(?:floor|street|st|ave|avenue|time|row|page|chapter|hole|level|try|attempt|round|period|one|line|shelf|half|quarter|draft|version|step|part|set|inning|stop|door|house|exit|platform|place|grad(?:e|ers?)|graders?|birthday|anniversary|edition|section|unit|lab|quiz|exam|test|paper|problem|question)s?\b""")
  private val unreadDay =
    rx(
      """\b(?:(?:next|this)\s+(?:week|weekend)|the\s+weekend|next\s+(?:month|year|semester)|(?:on|by|due)\s+(?:0?[1-9]|1[0-2])-(?:0?[1-9]|[12]\d|3[01])|in\s+(?:$MONTHS)|in\s+(?:a\s+)?(?:few|couple(?:\s+of)?|several|$NUMBERS)\s+(?:days|weeks|months?|years?))\b(?!['\u2019%/-])"""
    )
  /** A day already gone, unless it's what the thing is about: "email jo about yesterday at 5pm". */
  private val yesterday = rx("""\byesterday\b(?!['\u2019])""")
  private val nothingBefore = rx("""^[\s$TIME_GAP]*$""")

  private val dueWord = rx("""\bdue\b""")

  /** "essay is due friday" is the essay, but in "see what is due friday" the words stay. */
  private val isDue = rx("""(?:\s+(?:is|are)|['\u2019]s)\s+due\b""")
  private val isBeforeDay = rx("""(?:\s+(?:is|are)|['\u2019]s)\s+(?=$DAY_GAP)""")
  private val asksWhat = rx("""^\s*$|\b(?:what|whatever|who|when|which|how|where|why|that|it|this|there)$""")

  /** "stop by friday" is a visit, not something to stop by then. */
  private val visitsNext = rx("""\b(?:stop(?:ping)?|drop(?:ping)?|swing(?:ing)?|pop(?:ping)?)\s+$|^\s*come\s+$""")
  private val stopItself = rx("""\b(?:pit|full|one|bus|rest|truck|next|last|first|a|the|must)[\s-]+stop\s+$""")

  /** A title that is an exam ("chem exam 2", "midterm in room 204"), not one that only mentions it ("exam booklet"). */
  private val examItself =
    rx(
      """\b(?:exam|midterm)s?(?:\s+(?:exam|test))?(?:\s+(?:#?\d{1,2}|[ivx]{1,4}|one|two|three|four))?\s*(?:$|[,.;:!?(&/-]|(?:in|at|on|with|for|of|and|or|by|room|rm|ch|chapters?|covering|units?|part)\b)"""
    )

  /** Work around an exam ("study for chem exam", "email prof about midterm") and a checkup ("eye exam"). */
  private val notAnExam =
    rx(
      """^(?:study|review|email|ask|register|sign\s+up|return|pick\s+up|grade|call|text|message|tell|prep|prepare|cram|practice|schedule|reschedule|book|print|buy|get|read|finish|send|talk|check|look|submit|pay|go\s+over|plan|post|upload|create|cancel|bring|pack|drop|find|move|confirm|organi[sz]e)\b|\b(?:for|about|after|before|until|from|during)\s+(?:[a-z0-9'\u2019&-]+\s+){0,4}(?:exam|midterm)|\b(?:eye|vision|hearing|physical|dental|skin|medical|breast|prostate|pelvic|wellness|annual|vet|driving|driver'?s|road)\s+exam"""
    )
  private val leadingFiller = rx("""^(?:to|about|that|and)\s+""")
  private val trailingFiller = rx("""\s+(?:and|on|at|by|for|of)$""")
  private val endsInFiller = rx("""\s(?:and|on|at|by|for|of)[\s,;:.!-]*$""")
  private val fillerBeforeTime = rx("""\s(?:on|at|by|for)\s*$TIME_GAP[\s$DAY_GAP]*$""")

  /** The end of a sentence, left alone once the day or time before it was taken out: "Call the bank .", "Dentist . Bring". */
  private val looseStop = rx("""\s+[.!?]+$""")
  private val looseStopInside = rx("""\s+([.!?])(?=\s)""")
  private val spaces = Regex("""\s+""")

  /** "Thanks!" or "please" after the end of what was asked, which is said to Waypoint and isn't part of it. */
  private val signOff =
    rx("""(?:[,.!;]+\s*|\s+[-\u2013\u2014]\s+)(?:(?:ok|okay|many|and)\s+)*(?:thanks(?:\s+(?:a\s+lot|so\s+much|again))?|thank\s+(?:you|u)(?:\s+so\s+much)?|thx|ty|please|pls|cheers)[\s.!]*$""")

  /** The same with nothing before it, which only counts right after the day or the time: "call mom at 5pm thanks". */
  private val signOffAfterWhen = rx("""([$DAY_GAP$TIME_GAP])[\s,.!]*(?:thanks|thank\s+(?:you|u)|thx|please|pls)[\s.!]*$""")

  private val weekdays =
    mapOf(
      "mon" to DayOfWeek.MONDAY,
      "tue" to DayOfWeek.TUESDAY,
      "tus" to DayOfWeek.TUESDAY,
      "teu" to DayOfWeek.TUESDAY,
      "wed" to DayOfWeek.WEDNESDAY,
      "wen" to DayOfWeek.WEDNESDAY,
      "thu" to DayOfWeek.THURSDAY,
      "thr" to DayOfWeek.THURSDAY,
      "fri" to DayOfWeek.FRIDAY,
      "fir" to DayOfWeek.FRIDAY,
      "sat" to DayOfWeek.SATURDAY,
      "sun" to DayOfWeek.SUNDAY,
    )

  private val monthNumbers =
    listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec").withIndex().associate { it.value to it.index + 1 }

  /** An hour typed with no am or pm. Which half of the day it means is worked out once the day is known. */
  private data class Clock(val hour: Int, val minute: Int, val exact: Boolean)

  private class Hint(override val message: String) : Exception(message)

  /** The line as it's worked through: each pattern found is taken out, and what's left is the title. */
  private class Work(var text: String) {
    fun take(regex: Regex): MatchResult? = take(regex) { _, _, _ -> true }

    /** Takes the first match [accept] agrees to, given the text before and after it. */
    fun take(regex: Regex, accept: (match: MatchResult, before: String, after: String) -> Boolean): MatchResult? = take(regex, " ", accept)

    /** Takes a time, leaving [TIME_GAP] where it was. */
    fun takeTime(regex: Regex, accept: (match: MatchResult, before: String, after: String) -> Boolean = { _, _, _ -> true }): MatchResult? =
      take(regex, " $TIME_GAP ", accept)?.also { isTimeLed = it.value[0].lowercaseChar() in "@abf" }

    /** Whether the time taken had its own "at", so a word before it isn't the time's. */
    var isTimeLed = false
      private set

    /** Takes a day, leaving [DAY_GAP] where it was. */
    fun takeDay(regex: Regex, accept: (match: MatchResult, before: String, after: String) -> Boolean = { _, _, _ -> true }): MatchResult? =
      take(regex, " $DAY_GAP ", accept)

    /** Puts back a word that went with the day. */
    fun keepBeforeDay(word: String) {
      text = text.replace(DAY_GAP, "$word $DAY_GAP")
    }

    /** Takes a match as the others do, leaving [gap] in its place. */
    fun take(regex: Regex, gap: String, accept: (match: MatchResult, before: String, after: String) -> Boolean): MatchResult? {
      var match = regex.find(text)
      while (match != null) {
        val before = text.substring(0, match.range.first)
        val after = text.substring(match.range.last + 1)
        if (accept(match, before, after)) {
          text = before + gap + after
          return match
        }
        match = match.next()
      }
      return null
    }
  }

  fun parse(typed: String, now: LocalDateTime): CaptureResult {
    val raw = typed.trim()
    if (raw.isEmpty()) return CaptureResult.Empty

    // A long capture is titled by its first sentence, and the whole text is kept as the item's body.
    val (short, body) = CaptureTitle.shorten(raw)

    // A phone's keyboard and a voice note end a line with a stop.
    val head = if (body == null) signOff.replace(short, "").trimEnd('.', '!').trimEnd().ifEmpty { short }.replace(todoLead, "") else short
    return try {
      CaptureResult.Added(read(head, now).copy(body = body))
    } catch (hint: Hint) {
      CaptureResult.Hint(hint.message)
    }
  }

  /**
   * [parse] for a line that's kept as one item, once [parseApart] has left it whole. When it may hold more than that
   * one thing, all its words are kept as the body. When it may hold several that each say when, the item has the first
   * one's own day and time, never one thing's day with another's time, and [CaptureResult.Added.more] says so. The
   * PC's LocalCaptureExtras.AsOne is the same.
   */
  fun parseWhole(typed: String, now: LocalDateTime): CaptureResult {
    val result = parse(typed, now)
    val item = (result as? CaptureResult.Added)?.capture ?: return result
    if (item.body != null || OneRequest.isOne(typed, item.title)) return result
    val whole = item.copy(body = typed.trim())
    val own =
      OneRequest.firstOfSeveral(typed.trim())?.let { (parse(it, now) as? CaptureResult.Added)?.capture }
        ?: return CaptureResult.Added(whole)
    val kept = whole.copy(kind = own.kind, date = own.date, time = own.time, recurrence = own.recurrence, repeatMinutes = own.repeatMinutes)
    return CaptureResult.Added(kept, CaptureWords.MAYBE_SEVERAL)
  }

  /** A question, or something said to be done, which the PC looks up or ticks off and so never cuts up. */
  private val asksOrTells =
    rx("""^(?:what|when|where|which|who|whose|why|how|whats|whens|wheres|whos)\b|^(?:do|did|am|was|can|could|should|will|would|have)\s+(?:i|we)\b|\?$|^(?:(?:i(?:['\u2019]ve|['\u2019]m|\s+am|\s+have)?\s+)?(?:just\s+|already\s+)?(?:done|finished)(?:\s+with)?|i\s+(?:just\s+|already\s+)?did)\s+\S|^note(?:\s+to\s+self)?\s*:|^(?:(?:i\s+)?(?:just\s+)?spent\s|\$)""")

  /**
   * The things in a line that holds several, when each is surely one and says for itself when it is: "dentist friday
   * 3pm and gym saturday at 9am" is two. Null for one thing, and for a line that can't be told apart ("dentist friday
   * at 3 and gym at 5"), which [parse] reads as one, as before. The PC's LocalCaptureExtras.ReadApart is the same.
   */
  fun parseApart(typed: String, now: LocalDateTime): List<Capture>? {
    val text = typed.trim()
    if (asksOrTells.containsMatchIn(text)) return null
    val parts = OneRequest.apart(text) ?: return null
    return parts.map { part ->
      if (asksOrTells.containsMatchIn(part.trim())) return null
      (parse(part, now) as? CaptureResult.Added)?.capture ?: return null
    }
  }

  private fun read(head: String, now: LocalDateTime): Capture {
    val today = now.date
    val work = Work(dueAfterAll.replace(" $head ", " \$1 due "))
    val denied = generateSequence { work.take(notDue, " $DENIED_GAP ") { _, _, _ -> true }?.value }.toList()

    val pastDays =
      if (saysDue.containsMatchIn(work.text) && !dueInThePast.containsMatchIn(work.text)) PAST_DUE_DAYS_BEFORE_NEXT_YEAR else PAST_DAYS_BEFORE_NEXT_YEAR

    val repeatMinutes = work.take(keepReminding)?.let { ReminderPlan.KEEP_REMINDING_MINUTES }
    val asksToRemind = work.take(remindMe) != null
    val wantsReminder = asksToRemind || repeatMinutes != null

    // Repeats come first, since "every monday" holds a weekday too.
    var recurrence: Recurrence? = null
    var anchorWeekday: DayOfWeek? = null
    var anchorDay: Int? = null
    var often = " "
    var evening: Boolean? = null
    var isAfternoon = false

    // At night, 1 to 3 is after midnight.
    var isNight = false
    work.take(weekdayOfMonth)?.let { m ->
      throw Hint(if (m.groupValues[1].isNotEmpty() || m.groupValues[2].isNotEmpty()) CaptureWords.REPEAT_HINT else CaptureWords.DATE_HINT)
    }
    if (work.take(everyNthWeekday) != null) throw Hint(CaptureWords.REPEAT_HINT)
    if (work.take(everyDays) != null) throw Hint(CaptureWords.REPEAT_DAYS_HINT)
    work.take(everyN)?.let { m ->
      recurrence = Recurrence(unitOf(m.groupValues[2]), numberOf(m.groupValues[1]).coerceAtLeast(1))
    }
      ?: work.takeDay(everyWeekday)?.let { m ->
        recurrence = Recurrence(RecurrenceUnit.Week, if (m.groupValues[1].isEmpty()) 1 else 2)
        anchorWeekday = weekdayOf(m.groupValues[2])
      }
      ?: (work.take(nthOfMonth) { m, before, _ -> saysDayOfMonth.containsMatchIn(m.value) && before.last() !in "$.," } ?: work.take(monthOnNth))?.let { m ->
        val day = m.groupValues[1].toInt()
        if (day !in 1..31) throw Hint(CaptureWords.DATE_HINT)
        recurrence = Recurrence(RecurrenceUnit.Month, 1, day)
        anchorDay = day
      }
      ?: (work.take(everyUnit) ?: work.takeOften())?.let { m ->
        val word = m.groupValues[1].lowercase()
        often = m.value
        recurrence = Recurrence(unitOf(word), if (word.startsWith("bi")) 2 else 1)
        // "every night at 10" is 10 at night, and "every morning at 8" is 8 in the morning.
        evening =
          when (word) {
            "morning" -> false
            "afternoon", "evening", "night", "nightly" -> true
            else -> null
          }
        isAfternoon = word == "afternoon"
        isNight = word == "night" || word == "nightly"
      }

    var date: LocalDate? = null
    var clock: Clock? = null
    var deadline = false
    var wraps = false
    var visits = false
    var isTonight = false

    // The weekday named, when it's one that "next week" beside it can move, and whether "on" came before it.
    var named: DayOfWeek? = null
    var isTomorrow = false
    var namedAfterOn = false

    // Whether the day was read from a day of the week, which another one beside it would make two days.
    var byWeekday = false

    // "tuesday nov 3": the day of the week beside a date goes with it, and has to be that date's.
    fun weekdayBeside(on: LocalDate) {
      val beside = work.take(weekdayBefore) { m, before, _ -> !namedDay.containsMatchIn(before) && isDayToo(m.groupValues[1], before, head) } ?: return
      if (on.dayOfWeek != weekdayOf(beside.groupValues[1])) throw Hint(CaptureWords.DATE_HINT)
    }

    fun lasts(before: String) =
      endsInRange.containsMatchIn(before) || (lastsFor.containsMatchIn(before) && !setFor.containsMatchIn(before))

    // "due nov 14-15" could be due either day.
    fun askWhichIsDue() {
      if (deadline) throw Hint(CaptureWords.DATE_HINT)
    }

    fun lead(m: MatchResult) {
      val beforeDay = work.text.substringBeforeLast(DAY_GAP)
      if (m.groupValues[1].equals("by", true) && visitsNext.containsMatchIn(beforeDay) && !stopItself.containsMatchIn(beforeDay)) {
        visits = true
        work.keepBeforeDay("by")
        return
      }
      if (!asksToRemind && m.groupValues[1].equals("due", true)) work.take(isBeforeDay) { _, before, _ -> !asksWhat.containsMatchIn(before) }
      if (m.groupValues[1].isNotEmpty()) deadline = true
      // "remind me rent is due friday" is a reminder that rent is due.
      if (asksToRemind && m.groupValues[1].equals("due", true)) work.keepBeforeDay("due")
    }

    // Takes the end of "nov 14-15", which no item holds.
    fun takeDaysTo(year: Int?) {
      val start = date!!
      var isNextYear = false
      var endMonth = 0
      var endDay = 0
      val taken =
        work.takeDay(daysTo) { m, _, after ->
          fun group(number: Int) = m.groupValues[number]
          val month =
            when {
              group(2).isNotEmpty() -> monthOf(group(2))
              group(4).isNotEmpty() -> group(4).toInt()
              group(7).isNotEmpty() -> monthOf(group(7))
              else -> start.month.number
            }
          val isPlain = group(8).isNotEmpty()
          val day = listOf(3, 5, 6, 8).map(::group).first { it.isNotEmpty() }.toInt()
          val isRange = month in 1..12 && day in 1..YearMonth(start.year, month).lengthOfMonth() && (month != start.month.number || day > start.day)

          // "nov 14-12" is no range, but in "dec 12 - 20 people" and "nov 14 to 3 people" the number is something else.
          val isTight = m.groups[1]?.value?.isEmpty() == true
          if (!isRange && isPlain && isTight) throw Hint(CaptureWords.DATE_HINT)
          isNextYear = month < start.month.number
          endMonth = month
          endDay = day
          isRange && (!isPlain || isTight || rangeCanEnd.containsMatchIn(after))
        } ?: return
      if (year == null && taken.groupValues[9].isNotEmpty()) {
        // "dec 30 - jan 2, 2027" starts the year before the one it ends in.
        val starts = taken.groupValues[9].toInt().let { if (isNextYear) it - 1 else it }
        date = makeDate(starts, start.month.number, start.day, today, pastDays)
      } else if (year == null && start > today) {
        // "nov 20 - dec 28" on Dec 25 is still going on, so it began this November and not the next.
        startedLastYear(start, isNextYear, endMonth, endDay, today)?.let { date = it }
      }
      askWhichIsDue()
    }

    // "morning", "afternoon", "evening" or "night" when the line says it beside the day or the time.
    fun namedPart(): String? {
      evening?.let { return if (isAfternoon) "afternoon" else if (it) "evening" else "morning" }
      return listOf(partAfterDay, period, thisPart).firstNotNullOfOrNull { it.find(work.text) }?.let { it.groupValues[1].lowercase().ifEmpty { "night" } }
    }

    // "friday in two weeks" and "in two weeks on friday": the weekday is taken first, leaving the weeks to count.
    val beside =
      weekdayInWeeks.find(work.text)?.let { m ->
        val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
        val at = if (m.groupValues[1].isEmpty()) m.range.last + 1 - name.length else m.range.first
        work.text = work.text.replaceRange(at, at + name.length, " ")
        weekdayOf(name)
      }

    // "in 20 minutes" and "in 2 hours" are a moment; "in 3 days" is a day.
    work.take(inHalfHour)?.let { now.plusMinutes(30).let { at -> date = at.date; clock = Clock(at.hour, at.minute, true) } }
      ?: (work.take(spanFromNow) { _, before, _ -> !lasts(before) } ?: work.take(inSpan))?.let { m ->
        val count = numberOf(m.groupValues[1])
        val unit = m.groupValues[2].lowercase()
        when {
          unit.startsWith("min") -> now.plusMinutes(count.toLong()).let { date = it.date; clock = Clock(it.hour, it.minute, true) }
          unit.startsWith("h") -> now.plusHours(count.toLong()).let { date = it.date; clock = Clock(it.hour, it.minute, true) }
          // "friday in two weeks" is that week's Friday.
          else -> date = addSpan(beside?.let { nextWeekday(it, false, today) } ?: today, count, unit)
        }
      }

    var fromDay: MatchResult? = null
    if (date == null) {
      // The span is counted once the day is known. "on" stays in its place, so a short day name is still read.
      if (work.take(vagueSpanFromDay) != null || work.take(spanFromDay) { _, before, _ -> endsInRange.containsMatchIn(before) } != null) throw Hint(CaptureWords.DATE_HINT)
      fromDay =
        work.take(spanFromDay, " on ") { m, before, _ ->
          !lasts(before) && (!m.groupValues[1].equals("the", true) || m.groupValues[2].equals("day", true))
        }

      work.takeDay(holiday) { m, before, after -> isHoliday(m, before, after, today) }?.let { m ->
        lead(m)
        val coming = comingHoliday(m.groupValues[2], m.groupValues[4].toIntOrNull(), today)
        val weekdayToo = m.groupValues[3].ifEmpty { work.take(weekdayBefore)?.groupValues?.get(1) }
        if (weekdayToo != null && coming.dayOfWeek != weekdayOf(weekdayToo)) throw Hint(CaptureWords.DATE_HINT)
        date = coming
      }
        ?: work.takeDay(dayAfterTomorrow)?.let { lead(it); date = today.plusDays(2) }
        ?: work.takeDay(todayWord)?.let { m ->
          lead(m)
          date = today
          if (!m.groupValues[2].equals("today", true)) {
            evening = true
            isNight = true
            isTonight = true
          }
        }
        ?: work.takeDay(tomorrowWord)?.let { m ->
          lead(m)
          isTomorrow = true
          date = today.plusDays(1)
        }
        ?: work.takeDay(iso)?.let { m ->
          lead(m)
          date = makeDate(m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt(), today, pastDays).also(::weekdayBeside)
          if (work.takeDay(isoTo) != null) askWhichIsDue()
        }
        ?: work.takeDay(slashed, ::isSlashedDay)?.let { m ->
          lead(m)
          val year = m.groupValues[4].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
          date = makeDate(year, m.groupValues[2].toInt(), m.groupValues[3].toInt(), today, pastDays).also(::weekdayBeside)
          takeDaysTo(year)
        }
        ?: work.takeDay(monthDay)?.let { m ->
          lead(m)
          val year = m.groupValues[4].toIntOrNull()
          date = makeDate(year, monthOf(m.groupValues[2]), m.groupValues[3].toInt(), today, pastDays).also(::weekdayBeside)
          takeDaysTo(year)
        }
        ?: work.takeDay(dayMonth)?.let { m ->
          lead(m)
          val year = m.groupValues[4].toIntOrNull()
          val month = monthOf(m.groupValues[3])
          val day = m.groupValues[2].toInt()
          date = makeDate(year, month, day, today, pastDays).also(::weekdayBeside)
          val from =
            work.takeDay(daysFrom) { d, before, _ ->
              d.groupValues[2].toInt() in 1..<day && before.last() !in "/.:-" && !numbersLabel.containsMatchIn(before) && !numberLabel.containsMatchIn(before)
            }
          if (from == null) {
            takeDaysTo(year)
          } else {
            date = makeDate(year, month, from.groupValues[2].toInt(), today, pastDays)
            if (from.groupValues[1].isNotEmpty()) deadline = true
            askWhichIsDue()
          }
        }
        ?: work.takeDay(weekdayNth)?.let { m ->
          lead(m)
          date = comingDay(m.groupValues[3].toInt(), weekdayOf(m.groupValues[2]), today)
        }
        ?: (work.takeDay(weekday) { _, before, _ -> !namedFriday.containsMatchIn(before) } ?: work.takeDay(shortWeekdayLed, ::isLedShortDay))?.let { m ->
          lead(m)
          byWeekday = true
          val isNext = m.groupValues[2].equals("next", true) || m.groupValues[2].equals("nxt", true)
          val day = weekdayOf(m.groupValues[3])
          if (!isNext) named = day
          namedAfterOn = m.value.startsWith("on", true)
          date = nextWeekday(day, isNext, today)
        }
        ?: work
          .takeDay(nthDay) { m, _, after ->
            // An unled 1st to 5th may be the first to the fifth of something, so it takes "on" or "due" to be a day.
            val nth = m.groupValues[3].toInt()
            nth in 1..31 && dayCanEnd.containsMatchIn(after) && (!m.value.startsWith("the", true) || (nth > 5 && hasTime(work.text)))
          }
          ?.let { m -> lead(m); date = comingDay(m.groupValues[3].toInt(), null, today) }
        ?: (work.takeDay(shortWeekdayPart) { _, before, _ -> !notADayAfter.containsMatchIn(before) }
            ?: work.takeDay(shortWeekdayAtRange) { m, before, after -> !notADayAfter.containsMatchIn(before) && !isSatTest(m.groupValues[1], before, after) })
          ?.let { m -> byWeekday = true; named = weekdayOf(m.groupValues[1]); date = nextWeekday(weekdayOf(m.groupValues[1]), false, today) }
        ?: shortDayLast(work, more = false)?.let { byWeekday = true; named = it; date = nextWeekday(it, false, today) }
    }

    fromDay?.let { m ->
      val counted = date ?: throw Hint(CaptureWords.DATE_HINT)
      named = null
      val isBefore = m.groupValues[3].isNotEmpty()
      val day = addSpan(counted, numberOf(m.groupValues[1]) * if (isBefore) -1 else 1, m.groupValues[2].lowercase())
      if (isBefore && day.isBefore(today)) throw Hint(CaptureWords.DATE_HINT)
      date = day
    }

    if (clock == null) {
      val part = namedPart()
      val hasDay = date != null || recurrence != null
      var starts: Clock? = null
      clock =
        work
          .takeTime(timeRange) { m, before, after ->
            starts = rangeStart(m, before) ?: bareRangeStart(m, before, after, hasDay, part)
            starts != null
          }
          ?.let { m ->
            // "from 7 to 3" could be a day's work or a night's.
            val end = m.groupValues[9].toIntOrNull()
            starts?.also { wraps = !it.exact && m.groupValues[1].isNotEmpty() && m.groupValues[10].isEmpty() && end != null && end % 12 <= it.hour % 12 }
          }
          ?: work.takeTime(timeWord)?.let { m ->
            when (m.groupValues[1].lowercase()) {
              "midnight" -> Clock(0, 0, true)
              else -> Clock(12, 0, true)
            }
          }
          ?: work.takeTime(timeHalf)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            if (hour !in 1..12 || minute > 59) throw Hint(CaptureWords.TIME_HINT)
            Clock(hour % 12 + if (m.groupValues[3].equals("p", true)) 12 else 0, minute, true)
          }
          ?: work.takeTime(timeColon)?.let { m ->
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            if (hour > 23 || minute > 59) throw Hint(CaptureWords.TIME_HINT)
            Clock(hour, minute, exact = hour == 0 || hour > 12 || m.groupValues[1].startsWith("0"))
          }
          ?: work.takeTime(timeAt)?.let { m ->
            val hour = m.groupValues[1].toInt()
            if (hour > 23) throw Hint(CaptureWords.TIME_HINT)
            Clock(hour, 0, exact = hour == 0 || hour > 12)
          }
      // With no time to settle, "take the pill in the morning" keeps its words.
      (if (clock == null) null else work.take(period))?.let { m ->
        evening = m.groupValues[1].lowercase() != "morning"
        isAfternoon = m.groupValues[1].equals("afternoon", true)
        isNight = m.groupValues[2].isNotEmpty()

        // "friday at 1 at night" may be the night before or the night after.
        if (isNight && (date != null || anchorWeekday != null) && !isTonight && clock?.hour in 1..4) throw Hint(CaptureWords.HALF_HINT)
      }

      // "saturday night at 9" and "this evening at 8". With no time, or one that doesn't fit, the word stays.
      clock?.let { read ->
        var part = work.takeDay(partAfterDay) { m, _, _ -> fits(m.groupValues[1], read) }
        if (part == null && date == null && recurrence == null) {
          part = work.take(thisPart) { m, _, _ -> fits(m.groupValues[1], read) }?.also { date = today }
        }
        part?.let { m ->
          evening = m.groupValues[1].lowercase() != "morning"
          isAfternoon = m.groupValues[1].equals("afternoon", true)
          isNight = m.groupValues[1].equals("night", true)
        }
        if (isAfternoon && read.hour == 12) clock = read.copy(exact = true)
      }
      // "trash every thursday night": as in "every night", the part of the day says when, not what. One with more after
      // it, such as "night shift", may be the thing's name.
      if (clock == null && recurrence != null) work.takeDay(partAfterDay) { _, _, after -> nothingAfter.containsMatchIn(after) }
    }

    // "dentist fri 3pm": once the time is out, a short day name that ends the line is the day.
    if (date == null && clock != null) (shortDayLast(work, more = true) ?: shortDayBeforeTime(work))?.let { byWeekday = true; named = it; date = nextWeekday(it, false, today) }

    // "gym mon wed fri at 7am" and "call jo monday or tuesday" name more days than an item holds.
    if (byWeekday && !movesIt.containsMatchIn(work.text)) {
      val text = work.text
      val other =
        dayBeforeDay.findAll(text).firstOrNull {
          isDayToo(it.groupValues[1], text.substring(0, it.range.first), head) && !satTestBeforeDay.containsMatchIn(text.substring(0, it.range.last + 1))
        }
          ?: dayAfterDay.findAll(text).firstOrNull { isDayToo(it.groupValues[2], text.substring(0, it.range.last + 1 - it.groupValues[2].length), head) }
      // "Monday or tuesday" and "mon-fri" ask which day. "Mon wed fri" is one for each.
      if (other != null) throw Hint(if (asksWhichDay(other)) CaptureWords.DATE_HINT else CaptureWords.REPEAT_DAYS_HINT)
      if (dayAfterNext.containsMatchIn(text)) throw Hint(CaptureWords.DATE_HINT)
    }

    // "call jo before friday" is due by then.
    if (date != null && recurrence == null && work.take(beforeDay) != null) deadline = true

    // "reply to sam by end of day" is due today, and in "by friday eod" it says nothing more than the day does.
    // In "end of day report" the words are the thing's name.
    if (date != null) {
      work.text = endOfThatDay.replace(work.text) { it.groupValues[1] + " " }
    } else if (recurrence == null) {
      work.takeDay(endOfDay) { m, _, after -> m.groupValues[1].isNotEmpty() || dayCanEnd.containsMatchIn(after) }?.let { m ->
        date = today
        if (m.groupValues[1].isNotEmpty()) deadline = true
      }
    }

    // "finish today's reading" is for today, with its words kept.
    if (date == null && recurrence == null) {
      todaysThing.find(work.text)?.let { m ->
        date = today
        if (evening == null && m.groupValues[1].equals("tonight", true)) {
          evening = true
          isNight = true
          isTonight = true
        }
      }
    }

    // "move dentist from 2 to 3pm" is about something already there, so it isn't added for 3 today.
    if ((date != null || clock != null) && movesIt.containsMatchIn(work.text) && movesTo.containsMatchIn(work.text)) throw Hint(CaptureWords.MOVE_HINT)

    // "morning run sunday at 7" and "night shift friday at 10": the thing says which half of the day it's in.
    clock
      ?.takeIf { !it.exact && evening == null }
      ?.let { bare ->
        thingsPart(work.text)?.let { part ->
          if (bare.hour < (if (part == "evening") 4 else 5) || bare.hour == 12) throw Hint(CaptureWords.HALF_HINT)
          evening = part != "morning"
        }
      }

    // "breakfast at 8" is in the morning, even once today's 8 has gone.
    if (evening == null && clock?.let { !it.exact && it.hour in 5..11 } == true && isBreakfast.containsMatchIn(work.text)) evening = false

    // "wake up at 6 tomorrow" is 6 in the morning.
    if (evening == null && clock?.let { !it.exact && it.hour in 4..11 } == true && morningThing.containsMatchIn(work.text)) evening = false
    if (wraps) clock?.let { if (it.hour < 5 || (evening == null && it.hour <= 7)) throw Hint(CaptureWords.HALF_HINT) }

    // "tonight at 1" is after midnight, and 4 could be either. No evening is at 1.
    clock
      ?.takeIf { evening == true && !isAfternoon && !it.exact && it.hour in 1..4 && (isNight || it.hour < 4) }
      ?.let { small -> clock = if (isNight && small.hour < 4) small.copy(exact = true) else throw Hint(CaptureWords.HALF_HINT) }

    // "6am tonight" is a morning, and which one isn't said.
    if (isTonight) clock?.let { if (it.exact && it.hour in 5..11) throw Hint(CaptureWords.DATE_HINT) }

    fun isPastMidnight(at: LocalTime) = evening == true && (at.hour == 0 || (isNight && at.hour < 5))

    named?.let { day ->
      work
        .take(weekBesideDay) { _, before, after ->
          endsAtDay.containsMatchIn(before) ||
            (startsAtDay.containsMatchIn(after) && !weekAsTopic.containsMatchIn(before) && !(namedAfterOn && endsInFor.containsMatchIn(before)))
        }
        ?.let { m -> if (m.groupValues[3].isEmpty()) date = inNextWeek(day, if (m.groupValues[2].isEmpty()) 0 else 1, today) }
    }

    if (recurrence == null) {
      val leavesRepeat = (date != null || clock != null) && unreadRepeat.containsMatchIn(work.text)
      val leavesDays = date == null && pluralWeekday.containsMatchIn(work.text) && (clock != null || bareHours.containsMatchIn(work.text))
      if (leavesRepeat || leavesDays) throw Hint(CaptureWords.REPEAT_HINT)
    }
    if (date == null && recurrence == null && clock != null && namesUnreadDay(work.text)) throw Hint(CaptureWords.DATE_HINT)

    if (date != null && !asksToRemind && (work.take(isDue) { _, before, _ -> !asksWhat.containsMatchIn(before) } ?: work.take(dueWord)) != null) deadline = true

    // "remind me tomorrow morning to call jo" is to call jo, not "morning to call jo".
    if (clock == null) work.take(partFirst) { _, _, after -> isTomorrow || toNext.containsMatchIn(after) }

    // "log on" and "stop by at 5" end in a word that was typed as part of it, not one left behind by a day.
    work.text = signOffAfterWhen.replace(work.text, "\$1")
    val keepsLast = visits || endsInFiller.containsMatchIn(head) || (work.isTimeLed && fillerBeforeTime.containsMatchIn(work.text))
    val left = denied.fold(work.text.replace(DAY_GAP, " ").replace(TIME_GAP, " ").replace(NAME_GAP, often)) { text, words -> text.replaceFirst(DENIED_GAP, words) }
    val title = tidy(left, wantsReminder, keepsLast).ifEmpty { head.trim() }.let(::capitalize)
    val exam = examItself.containsMatchIn(title) && !notAnExam.containsMatchIn(title)

    // Which day and time it is, now that everything's been read.
    var time: LocalTime? = null
    val firstClock = clock
    val firstRecurrence = recurrence
    if (firstRecurrence != null) {
      // "daily at 8" is 8 in the morning every day, even once today's has gone.
      time = firstClock?.let { sensible(it, evening) }
      // "every friday night at 12" is the midnight that ends Friday.
      if (time?.let(::isPastMidnight) == true) anchorWeekday = anchorWeekday?.let { DayOfWeek(it.isoDayNumber % 7 + 1) }
      // A monthly repeat keeps the day it starts from, so the 31st stays the 31st after a short month.
      val repeat =
        if (firstRecurrence.unit == RecurrenceUnit.Month && anchorDay == null) {
          Recurrence.startingOn(RecurrenceUnit.Month, firstRecurrence.interval, date ?: today)
        } else {
          firstRecurrence
        }
      recurrence = repeat
      date = firstDate(repeat, anchorWeekday, anchorDay, date, time, now)
    } else if (firstClock != null) {
      val given = date
      if (given != null) {
        val at = resolveOn(firstClock, evening, given, now) ?: sensible(firstClock, evening)
        time = at
        // Midnight at night is the one that ends that day: "at 12 tonight" is the start of tomorrow. So is 1 tonight,
        // unless it's past midnight already and 1 is still to come.
        if (isPastMidnight(at) && !(isTonight && now.hour < 5 && LocalDateTime(given, at).isAfter(now))) date = given.plusDays(1)
      } else {
        // A time with no day is the next time it comes round: today, or tomorrow once it has passed.
        val todayAt = resolveOn(firstClock, evening, today, now)
        if (todayAt != null && LocalDateTime(today, todayAt).isAfter(now)) {
          date = today
          time = todayAt
        } else {
          val tomorrow = today.plusDays(1)
          date = tomorrow
          time = resolveOn(firstClock, evening, tomorrow, now) ?: sensible(firstClock, evening)
        }
      }
    }

    val kind =
      when {
        recurrence != null -> ItemKind.Reminder
        deadline && date != null && !asksToRemind -> ItemKind.Deadline
        exam && date != null && !wantsReminder -> ItemKind.Exam
        wantsReminder && (date != null || repeatMinutes != null) -> ItemKind.Reminder
        time != null -> ItemKind.Reminder
        else -> ItemKind.Task
      }
    return Capture(kind, title, null, date, time, recurrence, repeatMinutes)
  }

  /** Whether a holiday's name is the day meant. A plain "christmas" may be the season, so it takes a time or "on" to be the day. */
  private fun isHoliday(match: MatchResult, before: String, after: String, today: LocalDate): Boolean {
    val isLed = leadsToDay.containsMatchIn(match.value) || match.groupValues[1].isNotEmpty()
    val isDay = match.groupValues[2].lowercase().let { it.endsWith("eve") || it.endsWith("day") }
    if (match.value.startsWith("for", true)) return false
    if (match.groupValues[4].isNotEmpty() && match.groupValues[4].toInt() < today.year) return false
    if (!isLed && listOf(notOnHoliday, weekAsTopic, doesThing).any { it.containsMatchIn(before) }) return false
    val hasAnother = anotherDay.containsMatchIn(before + after)
    return if (dayCanEnd.containsMatchIn(after)) {
      isLed || isDay || (hasTime(before + after) && !goesOn.containsMatchIn(after) && !hasAnother)
    } else {
      isDay && holidayEvent.containsMatchIn(after) && !hasAnother
    }
  }

  /** A holiday in the year said, or the next time it comes round, which is today on the day itself. */
  private fun comingHoliday(name: String, inYear: Int?, today: LocalDate): LocalDate {
    val isEve = name.endsWith("eve", true)
    fun on(year: Int): LocalDate =
      when (name.first().lowercaseChar()) {
        'c', 'x' -> LocalDate(year, 12, if (isEve) 24 else 25)
        'n' -> if (isEve) LocalDate(year, 12, 31) else LocalDate(year, 1, 1)
        'h' -> LocalDate(year, 10, 31)
        'v' -> LocalDate(year, 2, 14)
        // Thanksgiving is the fourth Thursday of November.
        else -> nextWeekday(DayOfWeek.THURSDAY, false, LocalDate(year, 11, 22))
      }
    if (inYear != null) return on(inYear)
    return on(today.year).takeUnless { it.isBefore(today) } ?: on(today.year + 1)
  }

  /**
   * Whether "weekly" is a repeat, not part of the thing's name. "Cancel monthly subscription" and "submit weekly report
   * friday" are done once, but "take my daily pill at 8am" and "weekly meeting friday 3pm" come back.
   */
  private fun saysHowOften(match: MatchResult, before: String, after: String): Boolean {
    if (before.endsWith('-') || after.startsWith('-')) return false
    return afterAdverb.containsMatchIn(after) || (hasTime(after) && (before.isBlank() || match.value.lowercase() in setOf("daily", "nightly")))
  }

  /** Takes "weekly" when it says how often. Before the thing itself it is part of its name too, so [NAME_GAP] keeps its place. */
  private fun Work.takeOften(): MatchResult? =
    take(adverb) { m, before, after -> afterAdverb.containsMatchIn(after) && saysHowOften(m, before, after) } ?: take(adverb, " $NAME_GAP ", ::saysHowOften)

  /**
   * Whether a day's name beside another day is a day too: a full name, or a short one that isn't a noun, a verb or the
   * test. The [line] as typed says whether SAT is the test, since the words around it may have been taken out by then.
   */
  private fun isDayToo(name: String, before: String, line: String): Boolean =
    name.length > 4 || (!notADayAfter.containsMatchIn(before) && !isSatTest(name, line, ""))

  /**
   * Whether another day beside the one read is joined to it by "or", "to" or a dash, which asks which day is meant.
   * The pattern's first two groups are the day's name and that joiner, in the order they come.
   */
  private fun asksWhichDay(other: MatchResult): Boolean =
    other.groupValues.drop(1).take(2).any { it.isNotEmpty() && (!it[0].isLetter() || it.lowercase() in setOf("or", "to", "through", "thru")) }

  private fun hasTime(text: String): Boolean = listOf(timeWord, timeHalf, timeColon, timeAt).any { it.containsMatchIn(text) }

  /** Whether a day the parser can't read is left in the text, where it's when to do it rather than what to do. */
  private fun namesUnreadDay(text: String): Boolean {
    fun any(regex: Regex, accept: (match: MatchResult, before: String, after: String) -> Boolean) =
      regex.findAll(text).any { accept(it, text.substring(0, it.range.first), text.substring(it.range.last + 1)) }
    // "dinner for christmas eve at 6" may be the day itself, but "shop for christmas at 3" is before it.
    fun isForHoliday(before: String) =
      if (endsInHolidayFor.containsMatchIn(before)) !errand.containsMatchIn(before) else !weekAsTopic.containsMatchIn(before) && !doesThing.containsMatchIn(before)
    return any(unreadHoliday) { _, before, after -> (dayCanEnd.containsMatchIn(after) || holidayEvent.containsMatchIn(after)) && isForHoliday(before) } ||
      any(daysThing) { _, before, _ -> !doesThing.containsMatchIn(before) } ||
      any(yesterday) { _, before, _ -> !aboutThing.containsMatchIn(before) } ||
      any(unreadNth) { m, _, after ->
      if (m.groupValues[1].isNotEmpty()) !nthOfThings.containsMatchIn(after) else dayCanEnd.containsMatchIn(after)
    } ||
      any(unreadDay) { _, before, after ->
        !weekAsTopic.containsMatchIn(before) && (dayCanEnd.containsMatchIn(after) || nothingBefore.containsMatchIn(before))
      }
  }

  /** SAT in capitals, in a line that isn't all capitals, is likely the test. */
  private fun isSatTest(day: String, before: String, after: String): Boolean = day == "SAT" && (before + after).any { it.isLowerCase() }

  /**
   * Whether a short name after "on", "for" or "due" is a day. "Study for SAT" is about the test, and "shop for sun hat"
   * about a hat. With a time in the line, only a known thing after it says so, since "food for sat party at 3pm" is a day.
   */
  private fun isLedShortDay(match: MatchResult, before: String, after: String): Boolean {
    val day = match.groupValues[3]
    val isFor = match.value.startsWith("for", true)
    if (isSatTest(day, before, after) && (isFor || (match.value.startsWith("on", true) && workNext.containsMatchIn(before)))) return false
    if (!isFor || day.lowercase() !in setOf("sat", "sun")) return true
    return !satOrSunThing.containsMatchIn(after) &&
      (dayCanEnd.containsMatchIn(after) || weekNext.containsMatchIn(after) || hasTime(before + after))
  }

  /**
   * Whether "11/14" is a day. "24/7" and "50/50" aren't, and neither is a fraction with something to show it's an
   * amount: "1/2 gallon milk", "3/4 of chapter 5", "1 1/2 cups". Alone, 1/2 is January 2.
   */
  private fun isSlashedDay(match: MatchResult, before: String, after: String): Boolean {
    val month = match.groupValues[2].toInt()
    val day = match.groupValues[3].toInt()
    if (match.groupValues[4].isNotEmpty()) return true
    if ((month == 24 && day == 7) || (month == day && month > 12)) return false
    if (month >= day) return true
    if (measureNext.containsMatchIn(after)) return false
    if (day !in setOf(2, 3, 4, 5, 6, 8, 16) || leadsToDay.containsMatchIn(match.value)) return true
    if (partNext.containsMatchIn(after)) return endsInTake.containsMatchIn(before)
    if (takesAmount.containsMatchIn(before)) return dayCanEnd.containsMatchIn(after)

    // "size 8 1/2", but the 2 in "quiz 2 3/4" and the 3 in "at 3 3/4" belong to the word before them.
    val whole = wholeNumberLast.find(before) ?: return true
    val word = before.substring(0, whole.range.first + 1)
    return numberLabel.containsMatchIn(word) || numbersLabel.containsMatchIn(word) || endsInAt.containsMatchIn(word)
  }

  /** Whether a part of the day can hold the time: "saturday morning" can't hold 3pm, and a bare hour fits any. */
  private fun fits(part: String, clock: Clock): Boolean =
    !clock.exact ||
      when (part.lowercase()) {
        "morning" -> clock.hour < 12
        "afternoon" -> clock.hour in 12..17
        "evening" -> clock.hour == 0 || clock.hour >= 16
        else -> clock.hour < 5 || clock.hour >= 17
      }

  /**
   * When a range starts, or null when the two numbers aren't one. A start with no am or pm takes the end's, or the
   * other half when that would put it after the end: "2-3pm" is 2 in the afternoon and "9-5pm" is 9 in the morning.
   */
  private fun rangeStart(match: MatchResult, before: String): Clock? {
    fun group(number: Int) = match.groupValues[number].lowercase()
    val separator = group(7)
    val joined = separator.trim()
    val isDash = joined == "-" || joined == "\u2013" || joined == "\u2014"
    val isSpaced = separator != joined
    val isLed = group(1).isNotEmpty()
    val last = before.lastOrNull()
    if (last != null && (last in '0'..'9' || last in "$#/.:-\u2013\u2014")) return null
    val joins = if (joined == "and") group(1) == "between" else isDash || !movesTime.containsMatchIn(before)
    if (!joins) return null

    val start = exactMinutes(group(2), group(3), group(5), group(6))
    val end = exactMinutes(group(8), group(9), group(11), group(12))
    val endHour = group(9).toIntOrNull() ?: 0
    val endMinute = group(11).toIntOrNull() ?: 0
    val endHasColon = group(10) == ":"
    if (group(2).isNotEmpty() || group(6).isNotEmpty()) {
      // "2pm-3" is a range, but in "2pm - 3 people" the 3 may be anything.
      val endsInTime = end != null || (group(12).isEmpty() && endHour in 1..12 && endMinute <= 59 && (endHasColon || !isSpaced || isLed))
      return if (start != null && endsInTime) Clock(start / 60 % 24, start % 60, true) else null
    }

    val hour = group(3).toInt()
    val minute = group(5).toIntOrNull() ?: 0
    val hasColon = group(4) == ":"
    if (minute > 59) return null
    if (!hasColon && (numbersLabel.containsMatchIn(before) || (isDash && isSpaced && numberLabel.containsMatchIn(before)))) return null
    if (!isDash && !isLed && countsNext.containsMatchIn(before)) return null

    val canBeMorning = hour in 5..11
    if (end != null) {
      if (hour !in 1..12) return null
      val half = if (end >= 12 * 60) 12 * 60 else 0
      val same = hour % 12 * 60 + half + minute
      val from = if (same < end) same else if (canBeMorning) (same + 12 * 60) % (24 * 60) else return null
      return Clock(from / 60, from % 60, true)
    }

    // With no am or pm on either side, "2:30-4" and "14:00-15:30" are times and "2-3" may be anything.
    if (group(12).isNotEmpty() || (!hasColon && !endHasColon) || hour > 23 || endHour > 23 || endMinute > 59) return null
    val isExact = hour == 0 || hour > 12 || group(3).startsWith('0') || (endHasColon && endHour > 12)
    if (isExact) {
      if (hour > endHour) return null
    } else if (endHour !in 1..12 || (hour % 12 * 60 + minute >= endHour % 12 * 60 + endMinute && !canBeMorning)) {
      return null
    }
    return Clock(hour, minute, isExact)
  }

  /**
   * When a range of two bare numbers starts: "from 2 to 3 tomorrow", where the line has a day, or "7-9 tonight", where it
   * names a [part] of the day that holds the hour. Null when they may be anything else.
   */
  private fun bareRangeStart(match: MatchResult, before: String, after: String, hasDay: Boolean, part: String?): Clock? {
    fun group(number: Int) = match.groupValues[number]
    if (group(3).isEmpty() || group(9).isEmpty() || listOf(5, 6, 11, 12).any { group(it).isNotEmpty() }) return null
    val last = before.lastOrNull()
    if (last != null && (last in '0'..'9' || last in "$#/.:-\u2013\u2014")) return null
    if (!rangeCanEnd.containsMatchIn(after) || listOf(numbersLabel, numberLabel, takesNumbers).any { it.containsMatchIn(before) }) return null

    val hour = group(3).toInt()
    if (hour !in 1..12 || group(9).toInt() !in 1..12) return null
    val isAnd = group(7).trim().equals("and", true)
    if (group(1).isNotEmpty()) {
      val isDay = hasDay || shortDayNext.find(before)?.let { !notADayAfter.containsMatchIn(before.substring(0, it.range.first)) } == true
      return if (group(1).equals("between", true) == isAnd && isDay && !changesAmount.containsMatchIn(before)) Clock(hour, 0, false) else null
    }
    val fits =
      when (part) {
        null -> false
        "afternoon" -> hour == 12 || hour <= 5
        else -> hour in 5..11
      }
    return if (fits && !isAnd && !movesTime.containsMatchIn(before)) Clock(hour, 0, false) else null
  }

  /** The part of the day the line's thing is in: "morning run", "night shift", "movie night". Null when the thing is only mentioned. */
  private fun thingsPart(text: String): String? =
    listOf(partFirstThing, partOfThing, thingNight).firstNotNullOfOrNull { regex ->
      regex
        .findAll(text)
        .firstOrNull { m ->
          // The part is the first or last word of what matched.
          val before = text.substring(0, m.range.first + m.value.indexOf(m.groupValues[1]))
          !aboutThing.containsMatchIn(before) || goesFor.containsMatchIn(before)
        }
        ?.groupValues
        ?.get(1)
        ?.lowercase()
    }

  /** Minutes into the day, with midnight as the end of it, or null with no am, pm or word, or when there's no such time. */
  private fun exactMinutes(word: String, hourText: String, minuteText: String, half: String): Int? {
    if (word.isNotEmpty()) return if (word == "midnight") 24 * 60 else 12 * 60
    val hour = hourText.toIntOrNull() ?: 0
    val minute = minuteText.toIntOrNull() ?: 0
    if (half.isEmpty() || hour !in 1..12 || minute > 59) return null
    val at = hour % 12 * 60 + minute + if (half == "p") 12 * 60 else 0
    return if (at == 0) 24 * 60 else at
  }

  /**
   * The time a bare hour means on [day]: "at 4" is 4 in the afternoon, "at 9" is 9 in the morning unless that's gone
   * today and 9 in the evening isn't. Returns null when no sensible reading is still ahead on a [day] that's today.
   */
  private fun resolveOn(clock: Clock, evening: Boolean?, day: LocalDate, now: LocalDateTime): LocalTime? {
    val choices = readings(clock, evening)
    if (day != now.date) return choices.first()
    return choices.firstOrNull { LocalDateTime(day, it).isAfter(now) }
  }

  /** The first reading, for a day that's already gone or has none left. */
  private fun sensible(clock: Clock, evening: Boolean?): LocalTime = readings(clock, evening).first()

  /** The readings of an hour, earliest first: morning ones from 8 to noon, and evening ones up to 10 at night. */
  private fun readings(clock: Clock, evening: Boolean?): List<LocalTime> {
    val (hour, minute, exact) = clock
    if (exact) return listOf(LocalTime(hour, minute))
    val morning = if (hour in 8..12) LocalTime(hour, minute) else null
    val afternoon = if (hour in 1..10) LocalTime(hour + 12, minute) else null
    return when (evening) {
      true -> listOf(LocalTime(if (hour == 12) 0 else hour + 12, minute))
      false -> listOf(LocalTime(hour % 12, minute))
      null -> listOfNotNull(morning, afternoon).ifEmpty { listOf(LocalTime(hour % 24, minute)) }
    }
  }

  /** A repeat's first date: the next one to come, which is today when today's is still ahead. */
  private fun firstDate(
    recurrence: Recurrence,
    weekday: DayOfWeek?,
    dayOfMonth: Int?,
    given: LocalDate?,
    time: LocalTime?,
    now: LocalDateTime,
  ): LocalDate {
    val today = now.date
    val todayCounts = ReminderPlan.dueMoment(today, time).isAfter(now)
    return when {
      given != null -> given
      weekday != null -> {
        val ahead = (weekday.isoDayNumber - today.dayOfWeek.isoDayNumber + 7) % 7
        if (ahead == 0 && !todayCounts) today.plusDays(7) else today.plusDays(ahead.toLong())
      }
      dayOfMonth != null -> {
        val thisMonth = today.yearMonth.let { it.atDay(minOf(dayOfMonth, it.lengthOfMonth())) }
        if (thisMonth.isAfter(today) || (thisMonth == today && todayCounts)) thisMonth
        else today.yearMonth.plusMonths(1).let { it.atDay(minOf(dayOfMonth, it.lengthOfMonth())) }
      }
      todayCounts -> today
      else -> recurrence.next(today, today)
    }
  }

  /**
   * A short day name ending the line, unless a word before it makes it a noun or a verb ("the sun", "we sat"), or
   * it's the only thing typed and nothing [more], such as a time, came with it.
   */
  private fun shortDayLast(work: Work, more: Boolean): DayOfWeek? =
    work
      .takeDay(shortWeekdayLast) { m, before, after ->
        val isTest = isSatTest(m.groupValues[1], before, after)
        !notADayAfter.containsMatchIn(before) &&
          if (isTest) more && !testNext.containsMatchIn(before) else more || (before + after).isNotBlank()
      }
      ?.let { weekdayOf(it.groupValues[1]) }

  /** "wed 3pm lab": a short day name right before the time. */
  private fun shortDayBeforeTime(work: Work): DayOfWeek? =
    work
      .takeDay(shortWeekdayAtTime) { m, before, after -> !notADayAfter.containsMatchIn(before) && !isSatTest(m.groupValues[1], before, after) }
      ?.let { weekdayOf(it.groupValues[1]) }

  /** "on the 20th": the coming 20th (this month's, or the next month's that has one). For "friday the 20th" it has to be a Friday. */
  private fun comingDay(day: Int, weekday: DayOfWeek?, today: LocalDate): LocalDate {
    if (day !in 1..31) throw Hint(CaptureWords.DATE_HINT)
    var month = today.yearMonth
    while (day > month.lengthOfMonth() || month.atDay(day).isBefore(today)) month = month.plusMonths(1)
    return month.atDay(day).takeIf { weekday == null || it.dayOfWeek == weekday } ?: throw Hint(CaptureWords.DATE_HINT)
  }

  /** Weekday names mean the next one, and today's own name means today, as on the PC. "next friday" on a Friday is a week on. */
  private fun nextWeekday(day: DayOfWeek, next: Boolean, today: LocalDate): LocalDate {
    val ahead = (day.isoDayNumber - today.dayOfWeek.isoDayNumber + 7) % 7
    return today.plusDays(if (next && ahead == 0) 7L else ahead.toLong())
  }

  /** The day in the week after this one, or [more] weeks on. On a Sunday, next week may start tomorrow or a week later. */
  private fun inNextWeek(day: DayOfWeek, more: Int, today: LocalDate): LocalDate {
    if (today.dayOfWeek == DayOfWeek.SUNDAY && day != DayOfWeek.SUNDAY) throw Hint(CaptureWords.DATE_HINT)
    return today.plusDays(7L - today.dayOfWeek.isoDayNumber + day.isoDayNumber + more * 7)
  }

  private fun addSpan(day: LocalDate, count: Int, unit: String): LocalDate =
    when (unit.first()) {
      'd' -> day.plusDays(count.toLong())
      'w' -> day.plusWeeks(count.toLong())
      'm' -> day.plusMonths(count.toLong())
      else -> day.plusYears(count.toLong())
    }

  private fun makeDate(year: Int?, month: Int, day: Int, today: LocalDate, pastDays: Long): LocalDate {
    val chosen = year ?: today.year
    if (month !in 1..12 || day < 1 || chosen < 1) throw Hint(CaptureWords.DATE_HINT)
    if (day > YearMonth(chosen, month).lengthOfMonth()) throw Hint(CaptureWords.DATE_HINT)
    val date = LocalDate(chosen, month, day)
    if (year != null) return date

    // A day just gone is the one meant, across the year's edge too: "dec 31" on Jan 1 was yesterday.
    val gone = today.minusDays(pastDays)
    val lastYear = if (chosen > 1 && day <= YearMonth(chosen - 1, month).lengthOfMonth()) LocalDate(chosen - 1, month, day) else null
    return when {
      date.isBefore(gone) -> date.plusYears(1)
      date > today && lastYear != null && lastYear >= gone -> lastYear
      else -> date
    }
  }

  /**
   * The first day of a range read as starting in the year to come, a year back, when that range holds today:
   * "dec 1 - jan 15" on Jan 10. Null when it wouldn't, or the days don't exist that year.
   */
  private fun startedLastYear(start: LocalDate, endsNextYear: Boolean, endMonth: Int, endDay: Int, today: LocalDate): LocalDate? {
    val year = start.year - 1
    val endYear = if (endsNextYear) year + 1 else year
    if (year < 1 || start.day > YearMonth(year, start.month.number).lengthOfMonth()) return null
    if (endMonth !in 1..12 || endDay < 1 || endDay > YearMonth(endYear, endMonth).lengthOfMonth()) return null
    val began = LocalDate(year, start.month.number, start.day)
    return if (began <= today && LocalDate(endYear, endMonth, endDay) >= today) began else null
  }

  private fun tidy(text: String, wantsReminder: Boolean, keepsLast: Boolean): String {
    var title = text.replace(spaces, " ").replace(emptyBrackets, "").replace(spaces, " ").replace(" ,", ",").trim().replace(looseStop, "").replace(looseStopInside, "$1")
    var before: String
    do {
      before = title
      title = title.trim().trim(',', ';', ':', '-').trim()
      if (!keepsLast) title = trailingFiller.replace(title, "")
      if (wantsReminder || title.startsWith("and ", ignoreCase = true)) title = leadingFiller.replace(title, "")
    } while (title != before)
    return title
  }

  private fun capitalize(title: String): String =
    if (title.length > 1 && title[0].isLowerCase() && !title[1].isUpperCase()) title[0].uppercaseChar() + title.substring(1) else title

  private fun unitOf(word: String): RecurrenceUnit =
    when (word.lowercase()) {
      "week", "weekly", "biweekly", "bi-weekly" -> RecurrenceUnit.Week
      "month", "monthly" -> RecurrenceUnit.Month
      else -> RecurrenceUnit.Day
    }

  private fun weekdayOf(word: String): DayOfWeek = weekdays.getValue(word.lowercase().take(3))

  private fun monthOf(word: String): Int = monthNumbers.getValue(word.lowercase().take(3))

  private fun numberOf(word: String): Int =
    word.toIntOrNull()
      ?: when (word.lowercase()) {
        "a", "an", "one", "the" -> 1
        "two" -> 2
        "three" -> 3
        "four" -> 4
        "five" -> 5
        "six" -> 6
        "seven" -> 7
        "eight" -> 8
        "nine" -> 9
        "ten" -> 10
        "eleven" -> 11
        "twelve" -> 12
        else -> 2 // a couple, other, second
      }
}
