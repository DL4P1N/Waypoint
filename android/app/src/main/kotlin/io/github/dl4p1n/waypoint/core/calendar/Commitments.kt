package io.github.dl4p1n.waypoint.core.calendar

import kotlin.time.toJavaInstant
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One entry of the regular schedule: anything that happens every week, such as a class, a shift or a weekly
 * appointment. It replaces the PC's ClassMeeting (docs/general-calendar-plan.md 1.2 and 4.2). [startsOn] and [endsOn]
 * are an optional first and last day, and [skipDates] days it doesn't happen. An [end] at or before [start] runs past
 * midnight.
 */
data class ScheduleEntry(
  val id: String,
  val name: String,
  val type: EventType,
  val days: Set<DayOfWeek>,
  val start: LocalTime,
  val end: LocalTime,
  val place: String? = null,
  val travelMinutes: Int = 0,
  val leaveAlerts: Boolean = true,
  val planNight: Boolean = plansNightByDefault(type),
  val startsOn: LocalDate? = null,
  val endsOn: LocalDate? = null,
  val skipDates: Set<LocalDate> = emptySet(),
) {
  fun happensOn(date: LocalDate): Boolean =
    date.dayOfWeek in days &&
      (startsOn == null || !date.isBefore(startsOn)) &&
      (endsOn == null || !date.isAfter(endsOn)) &&
      date !in skipDates

  companion object {
    /** "Plan my night around it" starts on for a class, a shift and an appointment (plan 2.7). */
    fun plansNightByDefault(type: EventType) =
      type == EventType.Class || type == EventType.Shift || type == EventType.Appointment
  }
}

enum class CommitmentSource { Regular, Calendar, Typed }

/**
 * Something the user has to be at: a regular entry on one day, a calendar event of a type that counts, or a typed
 * item such as an exam or a work shift. [ref] points back at where it came from (an entry id, a calendar UID and
 * occurrence, or an item id). [planNight] says whether it counts for bedtime.
 */
data class Commitment(
  val start: ZonedDateTime,
  val end: ZonedDateTime,
  val title: String,
  val type: EventType,
  val source: CommitmentSource,
  val ref: String,
  val place: String? = null,
  val group: String? = null,
  val travelMinutes: Int = 0,
  val leaveAlerts: Boolean = false,
  val planNight: Boolean = true,
) {
  /** When to leave, for a commitment with leave alerts on and a way to get there. */
  val leaveBy: ZonedDateTime?
    get() = if (leaveAlerts && travelMinutes > 0) start.minusMinutes(travelMinutes.toLong()) else null

  companion object {
    /** Calendar event types that are commitments: they set bedtime and show as the next thing (plan 2.6, 2.7). */
    val calendarTypes = setOf(EventType.Class, EventType.Shift, EventType.Appointment, EventType.Exam)

    /**
     * A calendar occurrence as a commitment, or null when it isn't one: all-day, or a Deadline or plain Event.
     * [type] is the type in use (guessed or corrected). Hidden series and calendars should be left out by the caller.
     */
    fun fromCalendar(
      occurrence: CalendarOccurrence,
      type: EventType,
      zone: ZoneId,
      travelMinutes: Int = 0,
      leaveAlerts: Boolean = false,
    ): Commitment? {
      if (occurrence.allDay || type !in calendarTypes) return null
      val start = occurrence.start ?: return null
      val end = occurrence.end ?: start
      return Commitment(
        start = start.toJavaInstant().atZone(zone),
        end = end.toJavaInstant().atZone(zone),
        title = occurrence.title,
        type = type,
        source = CommitmentSource.Calendar,
        ref = "${occurrence.uid}/${occurrence.occurrence}",
        place = occurrence.location,
        group = occurrence.group,
        travelMinutes = travelMinutes,
        leaveAlerts = leaveAlerts && travelMinutes > 0,
        planNight = true,
      )
    }
  }
}

/**
 * Everything the user has to be at, joined: regular entries, calendar events and typed items, in the user's [zone].
 * It replaces the PC's class list for bedtime, Time to leave, the top bar and briefings (plan 1.2: IsBusy, FirstOn,
 * On, Next). The clock is passed in, never read.
 *
 * A regular entry gives way on a day when a calendar event is the same thing: same day, starting within
 * [SAME_START_MINUTES] minutes, and sharing a course code or a title (plan 2.5). The calendar's occurrence shows and
 * the entry fills in only where the calendar has nothing.
 */
class Commitments(
  val entries: List<ScheduleEntry>,
  calendar: List<Commitment>,
  private val zone: ZoneId,
  private val courseCode: Regex,
) {
  constructor(entries: List<ScheduleEntry>, calendar: List<Commitment>, zone: ZoneId, rules: GuessRules) :
    this(entries, calendar, zone, Regex(rules.courseCode.pattern))

  /** Calendar and typed commitments, soonest first. */
  private val dated = calendar.sortedBy { it.start.toInstant() }

  /** A day's commitments in order. */
  fun on(date: LocalDate): List<Commitment> {
    val fromCalendar = dated.filter { it.start.withZoneSameInstant(zone).toLocalDate() == date }
    val regular = entries.filter { it.happensOn(date) }
      .map { regularOn(it, date) }
      .filter { entry -> fromCalendar.none { sameThing(entry, it) } }
    return (fromCalendar + regular).sortedBy { it.start.toInstant() }
  }

  /** The earliest commitment on a day, or only those that count for bedtime with [planNightOnly]. */
  fun firstOn(date: LocalDate, planNightOnly: Boolean = false): Commitment? =
    on(date).firstOrNull { !planNightOnly || it.planNight }

  /** Whether something is going on at [now]. */
  fun isBusy(now: Instant): Boolean {
    val today = now.atZone(zone).toLocalDate()
    return listOf(today.minusDays(1), today).any { date ->
      on(date).any { !it.start.toInstant().isAfter(now) && it.end.toInstant().isAfter(now) }
    }
  }

  /** The next commitment that hasn't started yet, looking up to a year ahead. */
  fun next(now: Instant): Commitment? {
    var date = now.atZone(zone).toLocalDate()
    val last = date.plusDays(LOOK_AHEAD_DAYS)
    val lastDated = dated.lastOrNull()?.start?.withZoneSameInstant(zone)?.toLocalDate()
    while (!date.isAfter(last)) {
      on(date).firstOrNull { it.start.toInstant().isAfter(now) }?.let { return it }
      // Nothing regular and no calendar events left: stop early.
      if (entries.isEmpty() && (lastDated == null || date.isAfter(lastDated))) return null
      date = date.plusDays(1)
    }
    return null
  }

  /** Whether a calendar commitment is the same as a regular entry, for Settings: "CS 220 is also in Canvas". */
  fun sameAsEntry(entry: ScheduleEntry, commitment: Commitment): Boolean {
    val date = commitment.start.withZoneSameInstant(zone).toLocalDate()
    return entry.days.contains(date.dayOfWeek) && sameThing(regularOn(entry, date), commitment)
  }

  private fun regularOn(entry: ScheduleEntry, date: LocalDate): Commitment {
    val start = ZonedDateTime.of(date, entry.start, zone)
    val endDate = if (entry.end.isAfter(entry.start)) date else date.plusDays(1)
    return Commitment(
      start = start,
      end = ZonedDateTime.of(endDate, entry.end, zone),
      title = entry.name,
      type = entry.type,
      source = CommitmentSource.Regular,
      ref = entry.id,
      place = entry.place,
      travelMinutes = entry.travelMinutes,
      leaveAlerts = entry.leaveAlerts,
      planNight = entry.planNight,
    )
  }

  private fun sameThing(regular: Commitment, calendar: Commitment): Boolean {
    if (calendar.source != CommitmentSource.Calendar) return false
    val apart = Duration.between(regular.start.toInstant(), calendar.start.toInstant()).abs()
    if (apart > Duration.ofMinutes(SAME_START_MINUTES)) return false
    val codes = codes(regular.title, null)
    val shared = codes.isNotEmpty() && codes.intersect(codes(calendar.title, calendar.group)).isNotEmpty()
    return shared || normalTitle(regular.title) == normalTitle(calendar.title)
  }

  /** Course codes in a title or group, written without spaces or dashes: "CS 220" and "CS-220" are both "CS220". */
  private fun codes(title: String, group: String?): Set<String> =
    listOfNotNull(title, group).flatMap { text -> courseCode.findAll(text).map { it.value } }
      .map { it.replace(" ", "").replace("-", "") }
      .toSet()

  private fun normalTitle(title: String) = EventGuesser.tokens(title).joinToString(" ")

  companion object {
    const val SAME_START_MINUTES = 10L
    const val LOOK_AHEAD_DAYS = 366L
  }
}
