package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import kotlin.time.Duration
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
 * occurrence row id, or an item id). [planNight] says whether it counts for bedtime. A calendar event that stands in
 * for a regular entry that day has the entry's id as [entryId]. [leaveMinutes] is how long before the start Time to
 * leave says to go, which is [travelMinutes] unless the entry and the calendar each have their own way there. [series]
 * is the same for every occurrence of one repeating calendar event, and [occurrence] is that occurrence's key: when
 * the series first had it, written as 20261207T090000 or 20261207T150000Z, which a moved occurrence keeps. [done] is
 * a calendar event the user checked off, and [shownAsItem] one that shows as the typed item it matched.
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
  val entryId: String? = null,
  val leaveMinutes: Int = travelMinutes,
  val series: String? = null,
  val occurrence: String? = null,
  val done: Boolean = false,
  val shownAsItem: Boolean = false,
) {
  /** When to leave, for a commitment with leave alerts on and a way to get there. */
  val leaveBy: Instant?
    get() = if (leaveAlerts && leaveMinutes > 0) start - leaveMinutes.minutes else null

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
 * A regular entry and a calendar event that are the same thing count once (plan 2.5), by the PC's rules
 * (SameCommitment.cs), and both are held to shared/calendar/tests/schedule-vectors.json. They're the same on a day
 * when the event starts that day, their times overlap by at least a quarter of the shorter one or they start within
 * [SAME_START_MINUTES] minutes of each other, and they share a course code, a title, or (for two classes, two shifts or two appointments) a place. The
 * calendar's event is then what counts: it has that day's real title, time and place, and keeps what only the entry
 * knows, its minutes to get there, Time to leave and Plan my night.
 *
 * On a day with no such event, the entry gives way all the same when the calendar has it on that weekday both in an
 * earlier and in a later week: the same repeating event up to [LOOK_WEEKS] weeks off, or separate events with one
 * title up to [LOOK_WEEKS_APART] weeks off. Leaving the day out is then how a calendar says canceled or moved. Exams
 * and other one-off events of the course say nothing about the weeks between them. Otherwise the entry fills in. So a caller reads the calendar [LOOK_DAYS] days either side of the days it asks
 * about. An occurrence the calendar moved away from such a day is still the entry, at its new time.
 *
 * [plain] holds the calendars' timed events that aren't commitments themselves (plain events), which an entry can
 * still be the same as.
 */
class Commitments(
  val entries: List<ScheduleEntry>,
  calendar: List<Commitment>,
  private val zone: TimeZone,
  private val courseCode: Regex,
  plain: List<Commitment> = emptyList(),
) {
  constructor(entries: List<ScheduleEntry>, calendar: List<Commitment>, zone: TimeZone, rules: GuessRules, plain: List<Commitment> = emptyList()) :
    this(entries, calendar, zone, Regex(rules.courseCode.pattern), plain)

  private fun dayOf(moment: Instant): LocalDate = moment.toLocalDateTime(zone).date

  /** Calendar and typed commitments, soonest first, and by the day they start. */
  private val dated = calendar.sortedBy { it.start }
  private val datedOn: Map<LocalDate, List<Commitment>> = dated.groupBy { dayOf(it.start) }

  /** What an entry can be the same as, by the day it starts: the calendars' commitments and plain events, in the order given. */
  private val slotsOn: Map<LocalDate, List<Commitment>> = (calendar + plain).filter { it.source == CommitmentSource.Calendar }.groupBy { dayOf(it.start) }

  /**
   * A day's commitments in order. An entry shows as typed, as the calendar event that stands in for it, or not at all
   * when the calendar canceled or moved it. An event stands in once: a second entry it also covers is left out. An
   * entry the calendar moved to this day or this time is here as that event, with the entry's own minutes to get
   * there and Time to leave. A calendar event the user checked off counts for nothing, as on the PC: it isn't here,
   * and the entry it stands in for doesn't come back in its place. [withDone] gives those too, for Week, which draws
   * them crossed out.
   */
  fun on(date: LocalDate, withDone: Boolean = false): List<Commitment> {
    val slots = slotsOn[date].orEmpty()
    val used = HashSet<String>()
    val regular = ArrayList<Commitment>()
    for (entry in entries) {
      if (!entry.happensOn(date)) continue
      val slot = standIn(entry, date, slots)
      when {
        slot != null -> if (used.add(slot.ref)) regular += asEntry(entry, date, slot)
        !speaksFor(entry, date) -> regular += regularOn(entry, date)
      }
    }
    // An entry the calendar moved here, from another day or another time today, is still that entry.
    // The same feed under two calendar links has the moved meeting twice: it's still one entry.
    val moved = mutableSetOf<Pair<String, Instant?>>()
    for (slot in slots) {
      if (slot.ref in used) continue
      val entry = movedFrom(slot) ?: continue
      if (used.add(slot.ref) && moved.add(entry.id to originalStart(slot))) regular += asEntry(entry, date, slot)
    }
    return (datedOn[date].orEmpty().filter { it.ref !in used || it.source != CommitmentSource.Calendar } + regular).filter { withDone || !it.done }.sortedBy { it.start }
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
    return entry.days.contains(date.dayOfWeek) && sameThing(entry, date, commitment)
  }

  private fun startOf(entry: ScheduleEntry, date: LocalDate): Instant = LocalDateTime(date, entry.start).toInstant(zone)

  private fun endOf(entry: ScheduleEntry, date: LocalDate): Instant =
    LocalDateTime(if (entry.end > entry.start) date else date.plus(1, DateTimeUnit.DAY), entry.end).toInstant(zone)

  private fun regularOn(entry: ScheduleEntry, date: LocalDate): Commitment =
    Commitment(
      start = startOf(entry, date),
      end = endOf(entry, date),
      title = entry.name,
      type = entry.type,
      source = CommitmentSource.Regular,
      ref = entry.id,
      place = entry.place,
      travelMinutes = entry.travelMinutes,
      leaveAlerts = entry.leaveAlerts,
      planNight = entry.planNight,
    )

  /**
   * The entry on a day a calendar event stands in for it: the event's title, time and place (the entry's place when
   * the event has none, and the entry's length when the event has none), as an Exam when the event is one and
   * otherwise as the entry's own type. Time to leave uses the longer of the entry's and the calendar's ways there, of
   * those that have it on, and the night is planned around it when the entry says so or the event is a commitment.
   */
  private fun asEntry(entry: ScheduleEntry, date: LocalDate, slot: Commitment): Commitment {
    val leave = listOfNotNull(entry.travelMinutes.takeIf { entry.leaveAlerts && it > 0 }, slot.leaveMinutes.takeIf { slot.leaveAlerts && it > 0 }).maxOrNull()
    return slot.copy(
      end = if (slot.end > slot.start) slot.end else slot.start + (endOf(entry, date) - startOf(entry, date)),
      type = if (slot.type == EventType.Exam) EventType.Exam else entry.type,
      place = slot.place?.trim()?.takeIf { it.isNotEmpty() } ?: entry.place,
      travelMinutes = maxOf(entry.travelMinutes, slot.travelMinutes),
      leaveAlerts = leave != null,
      planNight = entry.planNight || slot.type in Commitment.calendarTypes,
      entryId = entry.id,
      leaveMinutes = leave ?: 0,
    )
  }

  /** The event among [slots] that stands in for the entry that day: the one that starts closest to its start, and of two as close, the first given. */
  private fun standIn(entry: ScheduleEntry, date: LocalDate, slots: List<Commitment>): Commitment? {
    if (slots.isEmpty()) return null
    val start = startOf(entry, date)
    return slots.filter { sameThing(entry, date, it) }.minByOrNull { (it.start - start).absoluteValue }
  }

  /** True when the calendar has the entry every week on this weekday, seen in an earlier and in a later week, so a day it leaves out is one it canceled or moved. */
  private fun speaksFor(entry: ScheduleEntry, date: LocalDate): Boolean {
    if (slotsOn.isEmpty()) return false
    fun seen(direction: Int) =
      (1..LOOK_WEEKS).flatMap { week ->
        val day = date.plus(7 * week * direction, DateTimeUnit.DAY)
        slotsOn[day].orEmpty().filter { it.type != EventType.Exam && sameThing(entry, day, it) }.map { week to it }
      }
    val before = seen(-1)
    if (before.isEmpty()) return false
    val after = seen(1)
    return before.any { (weeksBack, a) ->
      after.any { (weeksOn, b) ->
        (a.series != null && a.series == b.series) || (weeksBack <= LOOK_WEEKS_APART && weeksOn <= LOOK_WEEKS_APART && normal(a.title) == normal(b.title))
      }
    }
  }

  /**
   * The entry that [slot] is, moved (the PC's SameCommitment.MovedFrom): the calendar first had this occurrence at the
   * entry's time on a day the entry happens, nothing stands in for the entry there, and the calendar speaks for that
   * day, so the entry was left out of it. Null when it's no entry's.
   */
  private fun movedFrom(slot: Commitment): ScheduleEntry? {
    val original = originalStart(slot) ?: return null
    if (original == slot.start) return null
    val from = dayOf(original)
    val was = slot.copy(start = original, end = original + (slot.end - slot.start))
    return entries.firstOrNull { it.happensOn(from) && sameThing(it, from, was) && standIn(it, from, slotsOn[from].orEmpty()) == null && speaksFor(it, from) }
  }

  /**
   * When a repeating event's occurrence was first set for, from its key; null for a one-off or a whole-day event. A
   * key without a Z is on the series' own clock, which is another time zone's when the calendar's is, so what the
   * series' keys are [apart] from this zone is taken off.
   */
  private fun originalStart(slot: Commitment): Instant? = keyed(slot)?.let { key -> apart[slot.series]?.let { key - it } ?: key }

  /** The key read as this zone's time, or as UTC with a Z. */
  private fun keyed(slot: Commitment): Instant? {
    val found = OCCURRENCE_KEY.matchEntire(slot.occurrence ?: return null) ?: return null
    val (year, month, day, hour, minute, second) = found.destructured
    val local = runCatching { LocalDateTime(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(), second.toInt()) }.getOrNull() ?: return null
    return local.toInstant(if (found.groupValues[7].isNotEmpty()) TimeZone.UTC else zone)
  }

  /**
   * How far each series' keys are from this zone's time (the PC's SameCommitment.OnThisClock). Nothing kept says
   * which time zone a key is in, so it's told from the series: its occurrences that weren't moved are all as far from
   * their keys, an hour for an Eastern calendar read in Central. It's the distance most of a series' occurrences
   * share, two at least; with no two alike the keys are read as this zone's time.
   */
  private val apart: Map<String, Duration> by lazy {
    slotsOn.values.flatten().filter { it.series != null }.groupBy { it.series!! }.mapNotNull { (series, slots) ->
      val shared = slots.mapNotNull { slot -> keyed(slot)?.let { it - slot.start } }.groupingBy { it }.eachCount().filterValues { it >= 2 }
      val most = shared.values.maxOrNull() ?: return@mapNotNull null
      shared.filterValues { it == most }.keys.minBy { it.absoluteValue }.takeIf { it != Duration.ZERO }?.let { series to it }
    }.toMap()
  }

  /** Whether [slot] is [entry] as it happens on [date]. The entry's own first and last day aren't looked at. */
  private fun sameThing(entry: ScheduleEntry, date: LocalDate, slot: Commitment): Boolean {
    if (slot.source != CommitmentSource.Calendar || dayOf(slot.start) != date) return false
    val start = startOf(entry, date)
    val end = endOf(entry, date)
    val shared = minOf(slot.end, end) - maxOf(slot.start, start)
    val shorter = minOf(slot.end - slot.start, end - start)
    val overlaps = if (slot.end > slot.start) shared.isPositive() && shared * 4 >= shorter else slot.start >= start && slot.start < end
    if (!overlaps && (slot.start - start).absoluteValue > SAME_START_MINUTES.minutes) return false
    val codes = codes(entry.name, null)
    if (codes.isNotEmpty() && codes.intersect(codes(slot.title, slot.group)).isNotEmpty()) return true
    val title = normal(entry.name)
    if (title.isNotEmpty() && title == normal(slot.title)) return true
    val place = normal(entry.place)
    return placeCounts(entry.type, slot.type) && place.isNotEmpty() && place == normal(slot.place)
  }

  /** A shared place is enough for two classes (or a class and an exam), two shifts or two appointments, which can't be in one place twice. Two plain events can. */
  private fun placeCounts(entry: EventType, slot: EventType): Boolean =
    when (entry) {
      EventType.Class -> slot == EventType.Class || slot == EventType.Exam
      EventType.Shift -> slot == EventType.Shift
      EventType.Appointment -> slot == EventType.Appointment
      else -> false
    }

  /** Course codes in a title or group, written without spaces or dashes: "CS 220" and "CS-220" are both "CS220". */
  private fun codes(title: String, group: String?): Set<String> =
    listOfNotNull(title, group).flatMap { text -> courseCode.findAll(text).map { it.value } }.map { it.replace(" ", "").replace("-", "") }.toSet()

  private fun normal(text: String?) = EventGuesser.tokens(text.orEmpty()).joinToString(" ")

  companion object {
    const val SAME_START_MINUTES = 10L
    const val LOOK_AHEAD_DAYS = 366

    /** How many weeks before and after a day the calendar is looked at, to tell whether it speaks for that weekday. */
    const val LOOK_WEEKS = 5

    /** The same for events that aren't one repeating event but share a title, as some calendars write a weekly class. */
    const val LOOK_WEEKS_APART = 2

    /** An occurrence's key for a timed series: 20261207T090000 on the series' own clock, or 20261207T150000Z. */
    private val OCCURRENCE_KEY = Regex("""(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(Z?)""")

    /** The days either side of the ones asked about that a caller reads the calendar for. */
    const val LOOK_DAYS = 7 * LOOK_WEEKS

    /** The regular schedule joined with stored occurrences, each read with its calendar's settings. */
    fun of(entries: List<ScheduleEntry>, occurrences: List<StoredOccurrence>, calendars: Map<Long, CalendarInfo>, zone: TimeZone, courseCode: Regex): Commitments =
      Commitments(entries, occurrences.mapNotNull { it.toCommitment(calendars[it.calendarId]) }, zone, courseCode, occurrences.mapNotNull { it.toPlainEvent() })
  }
}
