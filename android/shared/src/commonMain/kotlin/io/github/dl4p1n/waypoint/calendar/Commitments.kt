package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/*
 * The Android app's core/calendar/Commitments.kt, ported to kotlinx-datetime. A commitment's start and end are
 * instants here, where Android keeps ZonedDateTimes; the zone lives in Commitments, which reads them as local days.
 */

/**
 * One entry of the regular schedule: anything that happens every week, such as a class, a shift or a weekly
 * appointment (docs/design/general-calendar-plan.md 1.2 and 4.2). [startsOn] and [endsOn] are an optional first and last
 * day, and [skipDates] days it doesn't happen. An [end] at or before [start] runs past midnight.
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
    date.dayOfWeek in days && (startsOn == null || date >= startsOn) && (endsOn == null || date <= endsOn) && date !in skipDates

  companion object {
    /** "Plan my night around it" starts on for a class, a shift and an appointment (plan 2.7). */
    fun plansNightByDefault(type: EventType) = type == EventType.Class || type == EventType.Shift || type == EventType.Appointment
  }
}

enum class CommitmentSource { Regular, Calendar, Typed }

/**
 * Something the user has to be at: a regular entry on one day, a calendar event of a type that counts, or a typed
 * item such as an exam or a work shift. [ref] points back at where it came from (an entry id, "calendar:" and an
 * occurrence row id, or an item id). [planNight] says whether it counts for bedtime.
 */
data class Commitment(
  val start: Instant,
  val end: Instant,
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
  val leaveBy: Instant?
    get() = if (leaveAlerts && travelMinutes > 0) start - travelMinutes.minutes else null

  companion object {
    /** Calendar event types that are commitments: they set bedtime and show as the next thing (plan 2.6, 2.7). */
    val calendarTypes = setOf(EventType.Class, EventType.Shift, EventType.Appointment, EventType.Exam)

    /**
     * A calendar occurrence as a commitment, or null when it isn't one: all-day, or a Deadline or plain Event.
     * [type] is the type in use (guessed or corrected). Hidden series and calendars should be left out by the caller.
     */
    fun fromCalendar(occurrence: CalendarOccurrence, type: EventType, travelMinutes: Int = 0, leaveAlerts: Boolean = false): Commitment? {
      if (occurrence.allDay || type !in calendarTypes) return null
      val start = occurrence.start ?: return null
      return Commitment(
        start = start,
        end = occurrence.end ?: start,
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
 * Everything the user has to be at, joined: regular entries, calendar events and typed items, in the user's [zone]
 * (plan 1.2: IsBusy, FirstOn, On, Next). The clock is passed in, never read.
 *
 * A regular entry gives way on a day when a calendar event is the same thing: same day, starting within
 * [SAME_START_MINUTES] minutes, and sharing a course code or a title (plan 2.5). The calendar's occurrence shows and
 * the entry fills in only where the calendar has nothing.
 */
class Commitments(val entries: List<ScheduleEntry>, calendar: List<Commitment>, private val zone: TimeZone, private val courseCode: Regex) {
  constructor(entries: List<ScheduleEntry>, calendar: List<Commitment>, zone: TimeZone, rules: GuessRules) :
    this(entries, calendar, zone, Regex(rules.courseCode.pattern))

  /** Calendar and typed commitments, soonest first. */
  private val dated = calendar.sortedBy { it.start }

  private fun dayOf(moment: Instant): LocalDate = moment.toLocalDateTime(zone).date

  /** A day's commitments in order. */
  fun on(date: LocalDate): List<Commitment> {
    val fromCalendar = dated.filter { dayOf(it.start) == date }
    val regular = entries.filter { it.happensOn(date) }.map { regularOn(it, date) }.filter { entry -> fromCalendar.none { sameThing(entry, it) } }
    return (fromCalendar + regular).sortedBy { it.start }
  }

  /** The earliest commitment on a day, or only those that count for bedtime with [planNightOnly]. */
  fun firstOn(date: LocalDate, planNightOnly: Boolean = false): Commitment? = on(date).firstOrNull { !planNightOnly || it.planNight }

  /** Whether something is going on at [now]. */
  fun isBusy(now: Instant): Boolean {
    val today = dayOf(now)
    return listOf(today.minus(1, DateTimeUnit.DAY), today).any { date -> on(date).any { it.start <= now && it.end > now } }
  }

  /** The next commitment that hasn't started yet, looking up to a year ahead. */
  fun next(now: Instant): Commitment? {
    var date = dayOf(now)
    val last = date.plus(LOOK_AHEAD_DAYS, DateTimeUnit.DAY)
    val lastDated = dated.lastOrNull()?.let { dayOf(it.start) }
    while (date <= last) {
      on(date).firstOrNull { it.start > now }?.let { return it }
      // Nothing regular and no calendar events left: stop early.
      if (entries.isEmpty() && (lastDated == null || date > lastDated)) return null
      date = date.plus(1, DateTimeUnit.DAY)
    }
    return null
  }

  /** Whether a calendar commitment is the same as a regular entry, for Settings: "CS 220 is also in Canvas". */
  fun sameAsEntry(entry: ScheduleEntry, commitment: Commitment): Boolean {
    val date = dayOf(commitment.start)
    return entry.days.contains(date.dayOfWeek) && sameThing(regularOn(entry, date), commitment)
  }

  private fun regularOn(entry: ScheduleEntry, date: LocalDate): Commitment {
    val endDate = if (entry.end > entry.start) date else date.plus(1, DateTimeUnit.DAY)
    return Commitment(
      start = LocalDateTime(date, entry.start).toInstant(zone),
      end = LocalDateTime(endDate, entry.end).toInstant(zone),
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
    if ((regular.start - calendar.start).absoluteValue > SAME_START_MINUTES.minutes) return false
    val codes = codes(regular.title, null)
    val shared = codes.isNotEmpty() && codes.intersect(codes(calendar.title, calendar.group)).isNotEmpty()
    return shared || normalTitle(regular.title) == normalTitle(calendar.title)
  }

  /** Course codes in a title or group, written without spaces or dashes: "CS 220" and "CS-220" are both "CS220". */
  private fun codes(title: String, group: String?): Set<String> =
    listOfNotNull(title, group).flatMap { text -> courseCode.findAll(text).map { it.value } }.map { it.replace(" ", "").replace("-", "") }.toSet()

  private fun normalTitle(title: String) = EventGuesser.tokens(title).joinToString(" ")

  companion object {
    const val SAME_START_MINUTES = 10L
    const val LOOK_AHEAD_DAYS = 366
  }
}
