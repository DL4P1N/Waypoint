package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.ZonedTime
import io.github.dl4p1n.waypoint.core.time.daysTo
import kotlinx.datetime.LocalTime

/** Where an event's type came from. Stored as guess, user or title, as on the PC. */
enum class TypeSource { Guess, User, Title }

enum class TypeRuleScope {
  /** Every occurrence of one series: same calendar, same UID. */
  Series,

  /** Every series in the calendar with the same title stem. */
  Title,
}

/** A correction the user made. Rules with no type only hide a series or set a reminder. */
data class TypeRule(
  val scope: TypeRuleScope,
  val key: String,
  val type: EventType?,
  val hidden: Boolean = false,
  /** Remind me before: minutes before, or CalendarCorrections.EVENING_BEFORE, or null for the type's own reminders. */
  val remindBefore: Int? = null,
)

/** The calendar an event came from. */
data class GuessCalendar(val name: String, val host: String? = null, val usually: EventType? = null)

/**
 * One event to sort. [start] and [end] are in the user's zone, so 11:59 PM is read as the user sees it and lengths
 * are real elapsed time. For an all-day event only the dates count, and [end] is the day after the last day, as in
 * iCalendar.
 */
data class GuessEvent(
  val uid: String,
  val title: String,
  val start: ZonedTime,
  val end: ZonedTime?,
  val allDay: Boolean,
  val rrule: String? = null,
  val location: String? = null,
  val description: String? = null,
  val seenWeekly: Boolean = false,
)

/**
 * [type] is what the app uses, [guess] the top type, and [unsure] means it belongs under Check these. [points] is
 * empty when a user rule decided.
 */
data class EventGuess(
  val type: EventType,
  val guess: EventType,
  val confidence: Int,
  val source: TypeSource,
  val unsure: Boolean,
  val points: Map<EventType, Int>,
)

/**
 * Sorts a calendar event into one of six types with fixed word and shape rules, no AI. A port of the PC's
 * Waypoint.Core/Calendar/EventGuesser.cs: both must give the same answer for every case in
 * shared/calendar/tests/guess-vectors.json.
 */
class EventGuesser(val rules: GuessRules) {
  private val groupSuffix = Regex(rules.groupSuffix)
  private val courseCode = Regex(rules.courseCode.pattern)
  private val address = Regex(rules.shape.address.pattern)
  private val phrases: List<Triple<EventType, Int, List<String>>> =
    rules.phrases.flatMap { list -> list.match.map { Triple(list.type, list.weight, tokens(it)) } }
  private val lateTime: LocalTime = LocalTime.parse(rules.shape.deadlineLike.lateTime)

  fun guess(event: GuessEvent, calendar: GuessCalendar, userRules: List<TypeRule> = emptyList()): EventGuess {
    // Step 0: the user's own corrections win outright.
    val typed = userRules.filter { it.type != null }
    val key = SeriesRules.keyFor(event.uid) { uid -> userRules.any { it.scope == TypeRuleScope.Series && it.key == uid } }
    typed.firstOrNull { it.scope == TypeRuleScope.Series && it.key == key }?.let {
      return decided(it.type!!, rules.userRules.series, TypeSource.User)
    }
    val stem = titleStem(event.title)
    typed.firstOrNull { it.scope == TypeRuleScope.Title && it.key == stem }?.let {
      return decided(it.type!!, rules.userRules.title, TypeSource.Title)
    }

    val (title, group) = splitGroup(event.title)
    val points = rules.types.associateWith { 0 }.toMutableMap()
    val words = tokens(title)

    // Step 1: phrases. Each type takes its best phrase, and the words they cover sit out step 2.
    val covered = BooleanArray(words.size)
    val best = mutableMapOf<EventType, Int>()
    for ((type, weight, phrase) in phrases) {
      var at = 0
      while (at + phrase.size <= words.size) {
        if (words.subList(at, at + phrase.size) == phrase) {
          for (index in at until at + phrase.size) covered[index] = true
          best[type] = maxOf(best[type] ?: 0, weight)
        }
        at++
      }
    }
    add(points, best)

    // Step 2: single words, from what the phrases left.
    best.clear()
    val left = words.filterIndexed { index, _ -> !covered[index] }.toSet()
    for (list in rules.words) {
      val skipped = list.unlessTitleHas?.any { it in words } ?: false
      if (list.match.any { it in left } && !skipped) {
        best[list.type] = maxOf(best[list.type] ?: 0, list.weight)
      }
    }
    add(points, best)

    // Step 3: a course code adds to whichever dated type is ahead, or else hints at a class.
    val hasCourseCode = group != null || courseCode.containsMatchIn(title)
    if (hasCourseCode) {
      val dated = rules.courseCode.datedTypes
      if (dated.any { points.getValue(it) > 0 }) {
        // The first listed wins a tie, so Exam beats Deadline.
        val ahead = dated.reduce { leader, type -> if (points.getValue(type) > points.getValue(leader)) type else leader }
        points[ahead] = points.getValue(ahead) + rules.courseCode.datedPoints
      } else {
        points[EventType.Class] = points.getValue(EventType.Class) + rules.courseCode.classPoints
      }
    }

    // Step 4: the shape of the event.
    val shape = rules.shape
    val timed = !event.allDay
    val end = event.end
    val seconds = if (end != null && end.instant > event.start.instant) {
      (end.instant - event.start.instant).inWholeSeconds
    } else {
      0L
    }
    val repeats = !event.rrule.isNullOrBlank() || event.seenWeekly

    if (timed && (seconds == 0L || isLate(event.start) || (end != null && isLate(end)))) {
      points.addPoints(shape.deadlineLike.type, shape.deadlineLike.points)
    }
    if (timed && repeatsWeekly(event) && within(seconds, shape.weeklyMeeting.minMinutes, shape.weeklyMeeting.maxMinutes)) {
      val weekly = shape.weeklyMeeting
      points.addPoints(weekly.type, if (hasCourseCode) weekly.pointsWithCourseCode else weekly.points)
    }
    if (timed && within(seconds, shape.longBlock.minMinutes, shape.longBlock.maxMinutes)) {
      points.addPoints(shape.longBlock.type, shape.longBlock.points)
    }
    if (!timed && rules.courseCode.datedTypes.all { points.getValue(it) == 0 }) {
      points.addPoints(shape.allDay.type, if (days(event) >= 2) shape.allDay.multiDayPoints else shape.allDay.points)
    }
    val place = event.location
    if (!repeats && place != null && address.containsMatchIn(place.trim())) {
      points.addPoints(shape.address.type, shape.address.points)
    }
    val description = event.description ?: ""
    val linkText = ((event.location ?: "") + " " + description.take(shape.videoLink.descriptionChars)).lowercase()
    if (shape.videoLink.hosts.any { linkText.contains(it) }) {
      points.addPoints(shape.videoLink.type, shape.videoLink.points)
    }

    // Step 5: the calendar it came from.
    val calendarRules = rules.calendar
    val nameWords = tokens(calendar.name)
    val host = (calendar.host ?: "").lowercase()
    calendar.usually?.let { points.addPoints(it, calendarRules.usuallyPoints) }
    val work = calendarRules.workCalendar
    if (timed && (work.nameWords.any { it in nameWords } || work.hostContains.any { host.contains(it) })) {
      points.addPoints(work.type, work.points)
    }
    val holiday = calendarRules.holidayCalendar
    if (holiday.nameWords.any { it in nameWords }) {
      points.addPoints(holiday.type, holiday.points)
    }

    // Step 6: anything could be a plain event.
    points.addPoints(rules.base.type, rules.base.points)

    // A stable sort, so ties keep the order of rules.types.
    val ranked = rules.types.sortedByDescending { points.getValue(it) }
    val margin = points.getValue(ranked[0]) - points.getValue(ranked[1])
    val confidence = minOf(MAX_CONFIDENCE, rules.confidencePerPoint * margin)
    val unsure = confidence < rules.threshold
    val used = if (unsure) calendar.usually ?: rules.fallback else ranked[0]
    return EventGuess(used, ranked[0], confidence, TypeSource.Guess, unsure, points.toMap())
  }

  /**
   * The key of a title rule: lowercased, course suffix removed, digit runs as #, spaces collapsed. "Quiz 4 [CHEM 110]"
   * and "Quiz 5" are both "quiz #".
   */
  fun titleStem(title: String): String {
    val lower = splitGroup(title).first.lowercase()
    return lower.replace(DIGIT_RUN, "#").replace(SPACES, " ").trim(' ')
  }

  /** Splits "Paper 2 [ENGL 101]" into "Paper 2" and "ENGL 101". The group is null without a suffix. */
  fun splitGroup(title: String): Pair<String, String?> {
    val match = groupSuffix.find(title) ?: return title to null
    val group = match.groups["group"]?.value?.trim().orEmpty()
    return (match.groups["title"]?.value ?: "") to group.ifEmpty { null }
  }

  private fun decided(type: EventType, confidence: Int, source: TypeSource) =
    EventGuess(type, type, confidence, source, unsure = false, points = emptyMap())

  private fun isLate(time: ZonedTime) = time.hour == lateTime.hour && time.minute == lateTime.minute

  private fun days(event: GuessEvent): Long {
    val end = event.end ?: return 1
    val days = event.start.date.daysTo(end.date)
    return if (days > 1) days else 1
  }

  companion object {
    private const val MAX_CONFIDENCE = 100
    private val DIGIT_RUN = Regex("[0-9]+")
    private val SPACES = Regex("[ \t\r\n]+")

    /** Lowercase, every character that isn't a letter or digit turned into a space, then split on spaces. */
    fun tokens(text: String): List<String> {
      val builder = StringBuilder(text.length)
      for (character in text.lowercase()) builder.append(if (character.isLetterOrDigit()) character else ' ')
      return builder.split(' ').filter { it.isNotEmpty() }
    }

    private fun within(seconds: Long, minMinutes: Int, maxMinutes: Int) =
      seconds >= minMinutes * 60L && seconds <= maxMinutes * 60L

    private fun repeatsWeekly(event: GuessEvent) =
      event.seenWeekly || (event.rrule ?: "").split(';').any { it.trim().equals("FREQ=WEEKLY", ignoreCase = true) }

    private fun add(points: MutableMap<EventType, Int>, best: Map<EventType, Int>) {
      for ((type, weight) in best) points.addPoints(type, weight)
    }

    private fun MutableMap<EventType, Int>.addPoints(type: EventType, amount: Int) {
      this[type] = getValue(type) + amount
    }
  }
}
