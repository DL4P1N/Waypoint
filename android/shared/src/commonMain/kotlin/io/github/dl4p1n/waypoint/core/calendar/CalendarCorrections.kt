package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.datetime.LocalDate

/** How a stored occurrence is typed: what [CalendarCorrections.apply] reads and changes. */
data class OccurrenceTyping(
  val eventUid: String,
  val title: String,
  val type: EventType,
  val guess: EventType,
  val confidence: Int,
  val source: TypeSource,
  val hidden: Boolean,
)

/** A series that Check these lists: one per calendar and event UID. */
data class UnsureSeries(val calendarId: Long, val eventUid: String, val title: String, val calendarName: String, val guess: EventType) {
  val line: String get() = CalendarCorrections.checkLine(title, calendarName, guess)
}

/** A live hidden rule as the Hidden list shows it. */
data class HiddenSeries(val ruleId: Long, val calendarId: Long, val title: String, val calendarName: String) {
  val line: String get() = "$title · $calendarName"
}

/**
 * Corrections to calendar event types (docs/design/general-calendar-plan.md 3.4): the words both apps use, and the rules'
 * meaning, the same as the PC's. A series rule's key is the event's own UID; a title rule's key is the title stem. A
 * series rule gives its type with the user's confidence, a title rule with the title confidence, and a live hidden
 * rule hides what it matches either way.
 */
object CalendarCorrections {
  const val WHAT_IS_THIS = "What is this?"
  const val HIDE_SERIES = "Hide this series"
  const val NOT_THE_SAME = "Not the same"
  const val SHOW_AGAIN = "Show again"
  const val HIDE = "Hide"

  /** The types in the order every list shows them. */
  val TYPES = listOf(EventType.Class, EventType.Exam, EventType.Deadline, EventType.Shift, EventType.Appointment, EventType.Event)

  fun name(type: EventType): String = if (type == EventType.Shift) "Work shift" else type.name

  fun article(type: EventType): String =
    when (type) {
      EventType.Class -> "a class"
      EventType.Exam -> "an exam"
      EventType.Deadline -> "a deadline"
      EventType.Shift -> "a work shift"
      EventType.Appointment -> "an appointment"
      EventType.Event -> "an event"
    }

  fun plural(type: EventType): String =
    when (type) {
      EventType.Class -> "classes"
      EventType.Exam -> "exams"
      EventType.Deadline -> "deadlines"
      EventType.Shift -> "work shifts"
      EventType.Appointment -> "appointments"
      EventType.Event -> "events"
    }

  fun typed(title: String, type: EventType) = "Every '$title' is ${article(type)} now."

  fun hid(title: String) = "Hid every '$title'."

  fun alsoFor(count: Int) = "Also for $count like it"

  fun moreTyped(count: Int, type: EventType) = if (count == 1) "1 more like it is ${article(type)} now." else "$count more like it are ${plural(type)} now."

  fun moreHid(count: Int) = "Hid $count more like it."

  fun notTheSame(title: String) = "$title and the calendar event show on their own now."

  fun showsAgain(title: String) = "$title shows again."

  // Remind me before (plan 2.7), for a whole series.

  const val REMIND_BEFORE = "Remind me before"
  const val NO_REMINDER = "No reminder"

  /** A rule's remind_before for 7:00 PM the evening before. */
  const val EVENING_BEFORE = -1

  /** The choices, in minutes, in the order the menu lists them. */
  val REMIND_CHOICES = listOf(15, 60, EVENING_BEFORE)

  fun remindChoice(minutes: Int): String =
    when (minutes) {
      EVENING_BEFORE -> "The evening before"
      60 -> "1 hour"
      else -> "$minutes minutes"
    }

  /** "Waypoint reminds you 1 hour before every 'Book club'." */
  fun reminding(title: String, minutes: Int): String =
    if (minutes == EVENING_BEFORE) "Waypoint reminds you the evening before every '$title'."
    else "Waypoint reminds you ${remindChoice(minutes)} before every '$title'."

  fun notReminding(title: String) = "No reminders for every '$title' now."

  // Settings, Schedule.

  const val USUALLY = "Usually"
  const val MIXED = "Mixed"
  const val TRAVEL = "Minutes to get there"
  const val TRAVEL_PROBLEM = "Minutes to get there has to be between 0 and 240."
  const val REMINDERS = "Reminders from this calendar"
  const val LEAVE = "Time to leave"
  const val OPTIONS_NOTE =
    "Time to leave comes before its classes, exams and appointments, earlier by the minutes to get there. Work shifts get none. With Usually on Work shift, its shifts count toward estimated pay."
  const val CHECK_NOTE = "Waypoint wasn't sure what these are. Pick one and it sticks for the whole series."
  const val HIDDEN_TITLE = "Hidden"
  const val MAX_TRAVEL = 240

  fun saved(name: String) = "Saved. $name uses these straight away."

  fun checkTitle(count: Int) = "Check these · $count"

  fun checkLine(title: String, calendarName: String, guess: EventType) = "$title · $calendarName · maybe ${name(guess)}"

  /** The minutes typed, or null when they aren't a whole number from 0 to 240. Blank means 0. */
  fun travel(text: String): Int? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return trimmed.toIntOrNull()?.takeIf { it in 0..MAX_TRAVEL }
  }

  /**
   * The occurrences' typing with the live [rules] applied straight away, as a read would: a typed series rule gives
   * its type with [rules]' series confidence (source User), else a typed title rule with the title confidence (source
   * Title). One no typed rule matches keeps its type. Hidden is worked out again from the live hidden rules.
   */
  fun apply(rows: List<OccurrenceTyping>, rules: List<TypeRule>, stem: (String) -> String, confidence: UserRuleConfidence): List<OccurrenceTyping> {
    val ruled = SeriesRules.ruled(rules)
    val series = rules.filter { it.scope == TypeRuleScope.Series && it.type != null }.associateBy { it.key }
    val titles = rules.filter { it.scope == TypeRuleScope.Title && it.type != null }.associateBy { it.key }
    val hiddenSeries = rules.filter { it.hidden && it.scope == TypeRuleScope.Series }.map { it.key }.toSet()
    val hiddenTitles = rules.filter { it.hidden && it.scope == TypeRuleScope.Title }.map { it.key }.toSet()
    return rows.map { row ->
      val s = stem(row.title)
      val key = SeriesRules.keyFor(row.eventUid) { it in ruled }
      val hidden = key in hiddenSeries || s in hiddenTitles
      val bySeries = series[key]
      val byTitle = titles[s]
      when {
        bySeries != null -> row.copy(type = bySeries.type!!, guess = bySeries.type, confidence = confidence.series, source = TypeSource.User, hidden = hidden)
        byTitle != null -> row.copy(type = byTitle.type!!, guess = byTitle.type, confidence = confidence.title, source = TypeSource.Title, hidden = hidden)
        else -> row.copy(hidden = hidden)
      }
    }
  }

  /**
   * How many other series (distinct event UIDs) in the calendar share [eventUid]'s title stem. Parts split off it that
   * have no rule of their own ([ruled] are those that do) follow its rule already, so they don't count.
   */
  fun likeIt(rows: List<OccurrenceTyping>, eventUid: String, stem: (String) -> String, ruled: Set<String> = emptySet()): Int {
    val mine = rows.firstOrNull { it.eventUid == eventUid }?.let { stem(it.title) } ?: return 0
    fun follows(uid: String) = uid == eventUid || (uid !in ruled && SeriesRules.baseOf(uid) == eventUid)
    return rows.filter { !follows(it.eventUid) && stem(it.title) == mine }.map { it.eventUid }.distinct().size
  }

  /**
   * Check these: one line per calendar and series whose rows were guessed under [threshold], aren't hidden, and have
   * an occurrence [today] or later. [rows] are the calendars still in use, with their names.
   */
  fun unsure(rows: List<UnsureRow>, today: LocalDate, threshold: Int): List<UnsureSeries> =
    rows
      .filter { it.source == TypeSource.Guess && it.confidence < threshold && !it.hidden && it.date >= today }
      .sortedWith(compareBy({ it.date }, { it.title }))
      .distinctBy { it.calendarId to it.eventUid }
      .map { UnsureSeries(it.calendarId, it.eventUid, it.title, it.calendarName, it.guess) }
}

/** A stored row as Check these reads it. */
data class UnsureRow(
  val calendarId: Long,
  val calendarName: String,
  val eventUid: String,
  val title: String,
  val date: LocalDate,
  val guess: EventType,
  val confidence: Int,
  val source: TypeSource,
  val hidden: Boolean,
)
