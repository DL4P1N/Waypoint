package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.IcsDates
import io.github.dl4p1n.waypoint.core.time.ZonedTime
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.startIn
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * One occurrence read from a calendar file. [occurrence] is "" for a one-off, else the original start written as the
 * series' DTSTART writes it: yyyyMMdd for all-day, yyyyMMddTHHmmssZ for UTC, yyyyMMddTHHmmss for a TZID or floating
 * time. Timed: [start] and [end] are instants and [date] is the start's date in the device zone. All-day: [start] and
 * [end] are null, [date] is the day and [endDate] the day after the last day. [summary] is the whole title with any
 * "[group]" suffix, for the guesser; [title] and [group] are it split. [rrule] is the series' RRULE text, if any.
 */
data class CalendarOccurrence(
  val uid: String,
  val occurrence: String,
  val title: String,
  val group: String?,
  val summary: String,
  val allDay: Boolean,
  val start: Instant?,
  val end: Instant?,
  val date: LocalDate,
  val endDate: LocalDate?,
  val location: String?,
  val description: String?,
  val repeats: Boolean,
  val rrule: String?,
) {
  /** The event as the guesser reads it, in the user's [zone]. */
  fun toGuessEvent(zone: TimeZone, seenWeekly: Boolean = false): GuessEvent = GuessEvent(
    uid = uid,
    title = summary,
    start = start?.let { ZonedTime(it, zone) } ?: ZonedTime.startOfDay(date, zone),
    end = if (allDay) endDate?.let { ZonedTime.startOfDay(it, zone) } else end?.let { ZonedTime(it, zone) },
    allDay = allDay,
    rrule = rrule,
    location = location,
    description = description,
    seenWeekly = seenWeekly,
  )
}

/**
 * What one read of a calendar file found. [unknownZones] are TZIDs that had to fall back to X-WR-TIMEZONE or the
 * device zone. [partialRepeats] is true when a rule part Waypoint can't read cut a series short, and [tooMany] when
 * the file had more than [IcsParser.MAX_OCCURRENCES] occurrences in the window and the rest were left out.
 */
data class IcsRead(
  val calendarName: String?,
  val occurrences: List<CalendarOccurrence>,
  val unknownZones: List<String>,
  val partialRepeats: Boolean,
  val tooMany: Boolean = false,
) {
  /**
   * Where a read that reached its limit stops speaking for the calendar: the start of the last occurrence it kept.
   * What's stored from then on stays, done marks and all, rather than counting as gone. Null for a whole read.
   */
  fun cutAt(deviceZone: TimeZone): Instant? = if (tooMany) occurrences.lastOrNull()?.let { it.start ?: it.date.startIn(deviceZone) } else null

  /** The status line for times read in a zone Waypoint doesn't know, in the PC's words. Null when it knew them all. */
  fun zoneNote(): String? =
    if (unknownZones.isEmpty()) null else "Some times may be off: the calendar uses a time zone Waypoint doesn't know (${unknownZones.joinToString(", ")})."

  companion object {
    /** Shown after a read with nothing in it, when there was something before: what was there stays until a second one. */
    const val EMPTY_NOTE = "It was empty this time, so Waypoint keeps what it had until it's read again."
  }
}

/**
 * Reads an iCalendar (.ics) file as text and expands its repeats itself, with no libraries, so the PC and the phone
 * can be checked against the same files in shared/calendar/tests. It never goes on the internet: a fetch step hands
 * it the downloaded text. See docs/design/general-calendar-plan.md sections 2.2 and 2.3.
 *
 * - Occurrences are kept from 30 days before [read]'s `now` to 180 days after: a start on or after the first and before
 *   the second. An all-day occurrence starts at midnight in the device zone.
 * - Repeats are expanded in the event's own zone, so 9:00 stays 9:00 across a clock change. A time in a gap moves
 *   forward by the gap and a time that happens twice takes the earlier one, as java.time does.
 * - A TZID is an IANA name, a name from [windowsZones], an offset such as GMT-0500, one whose VTIMEZONE has plain
 *   yearly rules ([IcsZoneRules]), or unknown: then X-WR-TIMEZONE, else the device zone. A floating time uses
 *   X-WR-TIMEZONE, else the device zone.
 */
class IcsParser(groupSuffix: String, private val windowsZones: Map<String, String>) {
  constructor(rules: GuessRules, zones: WindowsZones) : this(rules.groupSuffix, zones.zones)

  private val groupPattern = Regex(groupSuffix)

  /** Reads [text]. Throws [CalendarTooBigException] when it reaches one of [IcsLimits]. */
  fun read(text: String, deviceZone: TimeZone, now: Instant): IcsRead = read(text, deviceZone, now, IcsLimits.WORK)

  internal fun read(text: String, deviceZone: TimeZone, now: Instant, mostWork: Long): IcsRead {
    val windowStart = now - WINDOW_DAYS_BEFORE.days
    val windowEnd = now + WINDOW_DAYS_AFTER.days
    val file = collect(text)
    val read = Reading(deviceZone, windowStart, windowEnd, mostWork, file.zones)
    read.calendarZone = file.calendarProps["X-WR-TIMEZONE"]?.value?.trim()?.takeIf { it.isNotEmpty() }?.let {
      read.knownZone(it) ?: run { read.addUnknown(it); null }
    }

    val byUid = LinkedHashMap<String, MutableList<RawEvent>>()
    val numbered = HashMap<String, Int>()
    for (event in file.events) {
      val uid = event.first("UID")?.value?.trim()?.takeIf { it.isNotEmpty() } ?: nameFor(event, byUid.keys, numbered)
      byUid.getOrPut(uid) { mutableListOf() } += event
    }

    val found = mutableListOf<CalendarOccurrence>()
    for ((uid, events) in byUid) found += read.series(uid, events)

    val sorted = found.sortedWith(
      compareBy<CalendarOccurrence>({ it.start ?: it.date.startIn(deviceZone) }, { it.uid }, { it.occurrence }),
    )
    return IcsRead(
      calendarName = file.calendarProps["X-WR-CALNAME"]?.let { unescape(it.value, " ").trim() }?.takeIf { it.isNotEmpty() },
      occurrences = sorted.take(MAX_OCCURRENCES),
      unknownZones = read.unknown.toList(),
      partialRepeats = read.partial,
      tooMany = sorted.size > MAX_OCCURRENCES,
    )
  }

  /** One read's settings and findings. */
  private inner class Reading(
    val deviceZone: TimeZone,
    val windowStart: Instant,
    val windowEnd: Instant,
    private val mostWork: Long,
    private val fileZones: List<IcsZoneRules>,
  ) {
    var calendarZone: TimeZone? = null
    val unknown = LinkedHashSet<String>()
    var partial = false
    private val zones = HashMap<String, TimeZone?>()
    private var work = 0L
    private var characters = 0L

    /** Counts work before it's done, and stops the read at [IcsLimits.WORK]. */
    private fun spend(steps: Long) {
      work += steps
      if (work > mostWork) throw CalendarTooBigException()
    }

    fun addUnknown(name: String) {
      if (unknown.size < IcsLimits.SHOWN_ZONES) unknown += IcsLimits.cut(name, IcsLimits.SHOWN_ZONE_NAME)
    }

    val floatingZone: TimeZone get() = calendarZone ?: deviceZone

    fun knownZone(name: String): TimeZone? {
      if (name in zones) return zones[name]
      spend(IcsLimits.ZONE_COST)
      val zone = if (name.length > IcsLimits.ZONE_NAME) {
        null
      } else {
        (if (IcsZones.isShort(name)) fileZone(name) else null) ?: IcsZones.find(name, windowsZones) ?: fileZone(name)
      }
      zones[name] = zone
      return zone
    }

    /** The zone the file's own VTIMEZONE of this name describes, when that's plain enough to tell. */
    private fun fileZone(name: String): TimeZone? {
      val written = name.trim('"')
      val rules = fileZones.firstOrNull { it.name == written } ?: return null
      spend(IcsLimits.ZONE_RULES_COST)
      return rules.find(windowStart, windowEnd, windowsZones.values, ::spend)
    }

    fun zoneFor(tzid: String): TimeZone = knownZone(tzid) ?: run {
      addUnknown(tzid)
      floatingZone
    }

    /** A DATE or DATE-TIME value, with the zone its TZID or form gives. Null when it can't be read. */
    fun time(value: String, params: Map<String, String>): IcsTime? {
      val text = value.trim().substringBefore('/')
      DATE.matchEntire(text)?.let { return parseDate(text)?.let { IcsTime.Day(it) } }
      val (local, utc) = dateTime(text) ?: return null
      if (utc) return IcsTime.At(local, TimeZone.UTC, IcsTime.Form.Utc)
      val tzid = params["TZID"]?.trim()?.takeIf { it.isNotEmpty() }
      return if (tzid != null) {
        IcsTime.At(local, zoneFor(tzid), IcsTime.Form.Zoned)
      } else {
        IcsTime.At(local, floatingZone, IcsTime.Form.Floating)
      }
    }

    fun times(props: List<Prop>): List<IcsTime> =
      props.flatMap { prop -> prop.value.split(',').mapNotNull { spend(1); time(it, prop.params) } }

    fun inWindow(instant: Instant) = !instant.isBefore(windowStart) && instant.isBefore(windowEnd)

    fun dayStart(date: LocalDate): Instant = date.startIn(deviceZone)

    /**
     * Every occurrence of one UID. A calendar that gives several events one UID has only its newest version kept, by
     * SEQUENCE. Different events of the same version are all kept, the later ones under an id of their own with their
     * start in it, and the same one listed again counts once.
     */
    fun series(uid: String, events: List<RawEvent>): List<CalendarOccurrence> {
      val (all, changes) = events.partition { it.first("RECURRENCE-ID") == null }
      val newest = all.maxOfOrNull { it.sequence }
      val masters = all.filter { it.sequence == newest }
      if (masters.size <= 1) return one(uid, masters.firstOrNull(), changes)

      // Changes belong to the one that repeats.
      val changed = masters.firstOrNull { it.first("RRULE") != null || it.first("RDATE") != null } ?: masters[0]
      val ids = hashSetOf(uid)
      val listed = HashSet<Pair<String, Instant>>()
      val seen = HashSet<Pair<String, Instant>>()
      val found = mutableListOf<CalendarOccurrence>()
      for (master in masters) {
        spend(1)
        val start = master.first("DTSTART")?.let { time(it.value, it.params) } ?: continue
        if (!listed.add(shortTitle(master) to start.startInstant(deviceZone))) continue
        var id = uid
        if (listed.size > 1) {
          id = "$uid#${start.key()}"
          if (!ids.add(id)) id = "$id-${shortTitle(master)}"
        }
        // One listed for each date of a series that has them already isn't another event.
        found += one(id, master, if (master === changed) changes else emptyList()).filter { seen.add(it.summary to (it.start ?: dayStart(it.date))) }
      }
      return found
    }

    /** One event, its repeats, and the overrides that replace some of them. */
    private fun one(uid: String, master: RawEvent?, overrides: List<RawEvent>): List<CalendarOccurrence> {
      if (master != null && master.cancelled) return emptyList()

      val kept = LinkedHashMap<String, CalendarOccurrence>()
      // Where the series put each occurrence, before any override moves one.
      val originals = HashMap<String, IcsTime>()
      val keyAt = HashMap<Instant, String>()
      val rruleText = master?.first("RRULE")?.value?.trim()?.takeIf { it.isNotEmpty() }
      val masterStart = master?.first("DTSTART")?.let { time(it.value, it.params) }
      if (master != null && masterStart != null) {
        val isSeries = rruleText != null || master.first("RDATE") != null || overrides.isNotEmpty()
        if (!isSeries) {
          build(uid, "", master, masterStart, repeats = false, rrule = null)?.let { kept[""] = it }
        } else {
          for ((key, start) in expand(master, masterStart, rruleText)) {
            build(uid, key, master, start, repeats = true, rrule = rruleText)?.let {
              kept[key] = it
              originals[key] = start
              val at = start.startInstant(deviceZone)
              if (at !in keyAt) keyAt[at] = key
            }
          }
        }
      }

      // "This and all future" comes first, a cancel before a move, so a change to one later occurrence still counts. Of
      // two changes to the same one, the newer version does.
      val ordered = overrides
        .map { Override(it, it.first("RECURRENCE-ID")!!) }
        .sortedWith(compareBy({ if (!it.onward) 2 else if (it.event.cancelled) 0 else 1 }, { if (it.onward) it.id?.startInstant(deviceZone) else null }, { it.event.sequence }))
      for (override in ordered) {
        // Finding what it replaces looks through the occurrences kept so far.
        spend(1L + kept.size)
        val id = override.id ?: continue
        val event = override.event
        val from = (masterStart as? IcsTime.At)?.let { replacedInstant(id, it) }
        fun fromThere(key: String): Boolean {
          val original = originals[key] ?: return false
          return if (from != null) original.startInstant(deviceZone) >= from else original.localDate() >= id.localDate()
        }
        if (masterStart != null && override.onward && event.cancelled) {
          kept.keys.removeAll(::fromThere)
          continue
        }

        val changedStart = if (event.cancelled) null else event.first("DTSTART")?.let { time(it.value, it.params) }
        if (masterStart != null && override.onward && changedStart != null) {
          // The later ones move by as many days, to the same time of day as this one.
          val first = if (from != null) from.toLocalDateTime(masterStart.zone).date else id.localDate()
          val moved = if (changedStart is IcsTime.At && masterStart is IcsTime.At) masterStart.sameForm(changedStart.instant) else changedStart
          val days = first.daysTo(moved.localDate())
          for (later in kept.keys.filter(::fromThere)) {
            kept.remove(later)
            build(uid, later, event, moved.onDate(originals.getValue(later).localDate().plusDays(days)), repeats = true, rrule = rruleText)?.let { kept[later] = it }
          }
        }

        val key = when (masterStart) {
          null -> id.key()
          is IcsTime.Day -> IcsTime.Day(id.localDate()).key()
          is IcsTime.At -> keyAt[from!!] ?: masterStart.sameForm(from).key()
        }
        kept.remove(key)
        if (changedStart != null) build(uid, key, event, changedStart, repeats = true, rrule = rruleText)?.let { kept[key] = it }
      }
      return kept.values.toList()
    }

    /** A changed occurrence, and the one it names. [onward] is true when it says so for every later one too. */
    private inner class Override(val event: RawEvent, idProp: Prop) {
      val id: IcsTime? = time(idProp.value, idProp.params)
      val onward: Boolean = idProp.params["RANGE"].equals("THISANDFUTURE", ignoreCase = true)
    }

    /** The moment a RECURRENCE-ID names in a timed series: a whole day means the series' own time that day. */
    private fun replacedInstant(id: IcsTime, masterStart: IcsTime.At): Instant = when (id) {
      is IcsTime.At -> id.instant
      is IcsTime.Day -> LocalDateTime(id.date, masterStart.local.time).toInstant(masterStart.zone)
    }

    /** The series' starts in the window, keyed, from its RRULE and RDATEs, less its EXDATEs. */
    private fun expand(master: RawEvent, start: IcsTime, rruleText: String?): List<Pair<String, IcsTime>> {
      val found = LinkedHashMap<String, IcsTime>()
      val inWindowOf = { time: IcsTime -> inWindow(time.startInstant(deviceZone)) }

      if (rruleText == null) {
        if (inWindowOf(start)) found[start.key()] = start
      } else {
        val rule = RecurrenceRule.parse(rruleText, (start as? IcsTime.At)?.local?.time)
        val until = rule.until?.let { untilCheck(it, start) }
        val lastDate = windowEnd.toLocalDateTime(TimeZone.UTC).date.plusDays(2)
        val skipTo = windowStart.toLocalDateTime(TimeZone.UTC).date.plusDays(-2)

        // One that ended before the window, or starts after it, has nothing missing from it.
        val ended = (until != null && !until(start.onDate(skipTo))) || rule.countedOutBefore(start.localDate(), skipTo)
        if (!rule.supported && !ended && start.startInstant(deviceZone) < windowEnd) partial = true

        var made = 0
        var inWindowCount = 0
        rule.dates(start.localDate(), lastDate, skipTo, ::spend) { date ->
          if (rule.count != null && made >= rule.count) return@dates false
          val time = start.onDate(date)
          if (until != null && !until(time)) return@dates false
          made++
          val instant = time.startInstant(deviceZone)
          if (!instant.isBefore(windowEnd)) return@dates false
          if (inWindow(instant)) {
            found[time.key()] = time
            inWindowCount++
          }
          inWindowCount < MAX_PER_SERIES
        }
      }

      for (added in times(master.all("RDATE"))) {
        val time = when (start) {
          is IcsTime.Day -> IcsTime.Day(added.localDate())
          is IcsTime.At -> when (added) {
            is IcsTime.At -> start.sameForm(added.instant)
            is IcsTime.Day -> start.onDate(added.date)
          }
        }
        if (inWindowOf(time) && time.key() !in found) found[time.key()] = time
      }

      val removed = times(master.all("EXDATE"))
      val exInstants = removed.filterIsInstance<IcsTime.At>().map { it.instant }.toSet()
      val exDates = removed.map { it.localDate() }.toSet()
      val exDays = removed.filterIsInstance<IcsTime.Day>().map { it.date }.toSet()
      return found.entries.filter { (_, time) ->
        when (time) {
          is IcsTime.Day -> time.date !in exDates
          is IcsTime.At -> time.instant !in exInstants && time.local.date !in exDays
        }
      }.map { it.key to it.value }.take(MAX_PER_SERIES)
    }

    /** UNTIL as a test: a date, a UTC instant, or a floating time read in the series' zone. Inclusive. */
    private fun untilCheck(value: String, start: IcsTime): ((IcsTime) -> Boolean)? {
      val text = value.trim()
      if (DATE.matches(text)) {
        val last = parseDate(text) ?: return null
        return { time -> !time.localDate().isAfter(last) }
      }
      val (local, utc) = dateTime(text) ?: return null
      if (start is IcsTime.At) {
        val last = local.toInstant(if (utc) TimeZone.UTC else start.zone)
        return { time -> !time.startInstant(deviceZone).isAfter(last) }
      }
      val lastDay = lastDay(local, utc)
      return { time -> !time.localDate().isAfter(lastDay) }
    }

    /**
     * The last day of a whole-day series whose UNTIL has a time. That's its date as written, unless it's a UTC time that
     * is the very start or end of a day in the calendar's zone or this device's: then it's that day there.
     */
    private fun lastDay(until: LocalDateTime, utc: Boolean): LocalDate {
      fun isEdge(time: LocalTime) = time == LocalTime(0, 0) || time == LocalTime(23, 59, 59)
      if (utc && !isEdge(until.time)) {
        val instant = until.toInstant(TimeZone.UTC)
        for (zone in listOf(floatingZone, deviceZone)) {
          val local = instant.toLocalDateTime(zone)
          if (isEdge(local.time)) return local.date
        }
      }
      return until.date
    }

    /** One occurrence from an event's text and a start, with the event's own length. Null outside the window. */
    private fun build(uid: String, key: String, event: RawEvent, start: IcsTime, repeats: Boolean, rrule: String?): CalendarOccurrence? {
      if (!inWindow(start.startInstant(deviceZone))) return null
      spend(IcsLimits.OCCURRENCE_COST + event.props.size.toLong())
      val words = event.text ?: textOf(event).also { event.text = it }
      characters += uid.length + (rrule?.length ?: 0) + words.length
      if (characters > IcsLimits.TEXT) throw CalendarTooBigException()
      val common = { allDay: Boolean, startAt: Instant?, endAt: Instant?, date: LocalDate, endDate: LocalDate? ->
        CalendarOccurrence(
          uid, key, words.title, words.group, words.summary, allDay, startAt, endAt, date, endDate, words.location,
          words.description, repeats, rrule,
        )
      }
      return when (start) {
        is IcsTime.Day -> common(true, null, null, start.date, start.date.plusDays(allDayLength(event, start)))
        is IcsTime.At -> {
          val zoned = start.zoned
          val end = timedEnd(event, zoned)
          common(false, zoned.instant, end, zoned.instant.toLocalDateTime(deviceZone).date, null)
        }
      }
    }

    private fun textOf(event: RawEvent): EventText {
      val summary = IcsLimits.cut(unescape(event.first("SUMMARY")?.value.orEmpty(), " "), IcsLimits.TITLE_LENGTH)
      val match = groupPattern.find(summary)
      return EventText(
        summary = collapse(summary).ifEmpty { NO_TITLE },
        title = collapse(match?.groups?.get("title")?.value ?: summary).ifEmpty { NO_TITLE },
        group = match?.groups?.get("group")?.value?.let(::collapse)?.takeIf { it.isNotEmpty() },
        location = event.first("LOCATION")?.let { unescape(it.value, " ").trim() }?.takeIf { it.isNotEmpty() },
        // Trimmed, so Outlook's empty "\n" is no description.
        description = event.first("DESCRIPTION")?.let { unescape(it.value, "\n").trim() }?.takeIf { it.isNotEmpty() },
      )
    }

    /** How many days an all-day event covers: from DTEND or DURATION, at least one. */
    private fun allDayLength(event: RawEvent, start: IcsTime.Day): Long {
      val end = event.first("DTEND")?.let { time(it.value, it.params) }
      // Counted from the event's own first day, so every repeat is as long as the first one.
      val first = (event.first("DTSTART")?.let { time(it.value, it.params) } as? IcsTime.Day)?.date ?: start.date
      if (end is IcsTime.Day) return first.daysTo(end.date).coerceAtLeast(1)
      val length = event.first("DURATION")?.let { parseDuration(it.value) }
      if (length != null) return (length.days + length.seconds / SECONDS_PER_DAY).coerceAtLeast(1)
      return 1
    }

    /**
     * When an occurrence starting at [start] ends: the event's own DTEND to DTSTART length in real time, or its
     * DURATION (days on the wall clock, the rest in real time). With neither, it ends as it starts.
     */
    private fun timedEnd(event: RawEvent, start: ZonedTime): Instant {
      val ownStart = event.first("DTSTART")?.let { time(it.value, it.params) }
      val end = event.first("DTEND")?.let { time(it.value, it.params) }
      if (ownStart is IcsTime.At && end is IcsTime.At) {
        val length = end.instant - ownStart.instant
        return if (length.isNegative()) start.instant else start.instant + length
      }
      val length = event.first("DURATION")?.let { parseDuration(it.value) } ?: return start.instant
      return start.plusDays(length.days).instant + length.seconds.seconds
    }
  }

  companion object {
    const val WINDOW_DAYS_BEFORE = 30L
    const val WINDOW_DAYS_AFTER = 180L
    const val MAX_PER_SERIES = 500
    const val MAX_OCCURRENCES = 5000

    /** What an event without a title is called. */
    const val NO_TITLE = "(No title)"
    private const val SECONDS_PER_DAY = 86_400L

    private val DATE = Regex("^[0-9]{8}$")
    private val DATE_TIME = Regex("^([0-9]{8}T[0-9]{6})(Z?)$")
    private val SPACES = Regex("\\s+")
    private val DURATION = Regex("^([+-])?P(?:([0-9]+)W)?(?:([0-9]+)D)?(?:T(?:([0-9]+)H)?(?:([0-9]+)M)?(?:([0-9]+)S)?)?$")

    /** A date and time, and true when it ends in a Z for UTC. Null when it isn't one. */
    internal fun dateTime(text: String): Pair<LocalDateTime, Boolean>? {
      val match = DATE_TIME.matchEntire(text) ?: return null
      return (IcsDates.parseDateTime(match.groupValues[1]) ?: return null) to match.groupValues[2].isNotEmpty()
    }

    /**
     * The id for an event the calendar gave none: its start and title, so it stays the same wherever the event is in
     * the file, with a number when another has both. [numbered] holds the last number each name got, so a file of
     * thousands of them doesn't count up from 2 for every one.
     */
    private fun nameFor(event: RawEvent, taken: Set<String>, numbered: MutableMap<String, Int>): String {
      val name = "no-uid-${event.first("DTSTART")?.value?.trim().orEmpty()}-${shortTitle(event)}"
      var unique = name
      var number = numbered[name] ?: 1
      while (unique in taken) unique = "$name-${++number}"
      numbered[name] = number
      return unique
    }

    /** The start of an event's title, for an id. */
    private fun shortTitle(event: RawEvent): String =
      IcsLimits.cut(collapse(IcsLimits.cut(unescape(event.first("SUMMARY")?.value.orEmpty(), " "), IcsLimits.TITLE_LENGTH)), 100)

    private fun parseDate(text: String): LocalDate? = IcsDates.parseDate(text)

    private fun collapse(text: String) = text.replace(SPACES, " ").trim()

    private class Length(val days: Long, val seconds: Long)

    /** An iCalendar DURATION such as PT50M, P1D or P1W. A negative one counts as no length. */
    private fun parseDuration(text: String): Length? {
      val match = DURATION.matchEntire(text.trim().uppercase()) ?: return null
      if (match.groupValues[1] == "-") return Length(0, 0)
      fun part(index: Int) = match.groupValues[index].toLongOrNull() ?: 0L
      return Length(part(2) * 7 + part(3), part(4) * 3600 + part(5) * 60 + part(6))
    }

    /**
     * Undoes iCalendar text escapes. An escaped newline becomes [newline]: a space in SUMMARY and LOCATION, a line
     * break in DESCRIPTION.
     */
    internal fun unescape(text: String, newline: String): String {
      val out = StringBuilder(text.length)
      var index = 0
      while (index < text.length) {
        val character = text[index]
        if (character == '\\' && index + 1 < text.length) {
          when (val next = text[index + 1]) {
            'n', 'N' -> out.append(newline)
            '\\', ',', ';', ':' -> out.append(next)
            else -> out.append(character).append(next)
          }
          index += 2
        } else {
          out.append(character)
          index++
        }
      }
      return out.toString()
    }

    /**
     * Joins folded lines: a line that starts with a space or tab carries on the one before. Lines end in CRLF, LF or CR,
     * and empty ones are dropped. Each line is put together once, however many folds it has.
     */
    private fun unfold(text: String): List<String> {
      val lines = mutableListOf<String>()
      val joined = StringBuilder()
      fun finish() {
        if (joined.isEmpty()) return
        if (lines.size >= IcsLimits.LINES) throw CalendarTooBigException()
        lines += joined.toString()
        joined.clear()
      }

      var start = if (text.startsWith('\uFEFF')) 1 else 0
      for (index in start..text.length) {
        if (index < text.length && text[index] != '\r' && text[index] != '\n') continue
        if (index > start) {
          val folded = joined.isNotEmpty() && (text[start] == ' ' || text[start] == '\t')
          if (!folded) finish()
          val from = if (folded) start + 1 else start
          if (joined.length + index - from > IcsLimits.LINE_LENGTH) throw CalendarTooBigException()
          joined.append(text, from, index)
        }
        start = index + 1
      }
      finish()
      return lines
    }

    /** Gathers the calendar's own properties, each VEVENT's, and the VTIMEZONE blocks. */
    private fun collect(text: String): RawFile {
      val lines = unfold(text)
      val calendarProps = mutableMapOf<String, Prop>()
      val events = mutableListOf<RawEvent>()
      val zones = mutableListOf<IcsZoneRules>()
      val stack = ArrayDeque<String>()
      var current: MutableList<Prop>? = null
      for (line in lines) {
        val prop = Prop.parse(line) ?: continue
        when (prop.name) {
          "BEGIN" -> {
            val name = prop.value.trim().uppercase()
            stack.addLast(name)
            if (stack.size > IcsLimits.DEPTH) throw CalendarTooBigException()
            when (name) {
              "VEVENT" -> current = mutableListOf()
              "VTIMEZONE" -> zones += IcsZoneRules()
              "STANDARD", "DAYLIGHT" -> if ("VTIMEZONE" in stack) zones.last().parts += RawEvent(mutableListOf())
            }
          }
          "END" -> {
            val name = prop.value.trim().uppercase()
            // END:VEVENT ends the event even when a block inside it, such as a VALARM, was never closed.
            if (name == "VEVENT" && "VEVENT" in stack) {
              current?.let { events += RawEvent(it) }
              current = null
              if (events.size > IcsLimits.EVENTS) throw CalendarTooBigException()
            }
            val at = stack.lastIndexOf(name)
            if (at >= 0) while (stack.size > at) stack.removeLast()
          }
          else -> when (stack.lastOrNull()) {
            "VEVENT" -> current?.add(prop)
            "VCALENDAR" -> if (prop.name !in calendarProps) calendarProps[prop.name] = prop
            "VTIMEZONE" -> if (prop.name == "TZID") zones.last().name = prop.value.trim().trim('"')
            "STANDARD", "DAYLIGHT" -> if (stack.getOrNull(stack.size - 2) == "VTIMEZONE") zones.last().parts.last().props += prop
          }
        }
      }
      return RawFile(calendarProps, events, zones)
    }
  }

  private class RawFile(val calendarProps: Map<String, Prop>, val events: List<RawEvent>, val zones: List<IcsZoneRules>)

  /** One event's own words, worked out once and shared by all its repeats. */
  internal class EventText(val summary: String, val title: String, val group: String?, val location: String?, val description: String?) {
    val length: Long = summary.length.toLong() + title.length + (group?.length ?: 0) + (location?.length ?: 0) + (description?.length ?: 0)
  }

  /** One event's own lines, or those of one part of a VTIMEZONE. */
  internal class RawEvent(val props: MutableList<Prop>) {
    internal var text: EventText? = null

    fun first(name: String): Prop? = props.firstOrNull { it.name == name }

    fun all(name: String): List<Prop> = props.filter { it.name == name }

    /** SEQUENCE: how many times the event was changed. 0 when it doesn't say. */
    val sequence: Int get() = first("SEQUENCE")?.value?.trim()?.takeIf { text -> text.all { it in '0'..'9' } }?.toIntOrNull() ?: 0

    val cancelled: Boolean get() = first("STATUS")?.value?.trim().equals("CANCELLED", ignoreCase = true)
  }

  /**
   * One content line: NAME;PARAM=value;PARAM="quoted:value":VALUE. A colon inside quotes isn't the separator, and nor is
   * the one in an unquoted TZID=tzone://Microsoft/Utc.
   */
  internal class Prop(val name: String, val params: Map<String, String>, val value: String) {
    companion object {
      fun parse(line: String): Prop? {
        var quoted = false
        var colon = -1
        for (index in line.indices) {
          when (line[index]) {
            '"' -> quoted = !quoted
            ':' -> if (!quoted && !line.substring(maxOf(0, index - 6), index).equals("=tzone", ignoreCase = true)) { colon = index; break }
          }
        }
        if (colon <= 0) return null
        val head = splitOutsideQuotes(line.substring(0, colon))
        val params = head.drop(1).mapNotNull { param ->
          val equals = param.indexOf('=')
          if (equals <= 0) null else param.substring(0, equals).trim().uppercase() to param.substring(equals + 1).trim().trim('"')
        }.toMap()
        return Prop(head[0].trim().uppercase(), params, line.substring(colon + 1))
      }

      private fun splitOutsideQuotes(text: String): List<String> {
        val parts = mutableListOf<String>()
        val part = StringBuilder()
        var quoted = false
        for (character in text) {
          when {
            character == '"' -> { quoted = !quoted; part.append(character) }
            character == ';' && !quoted -> { parts += part.toString(); part.clear() }
            else -> part.append(character)
          }
        }
        parts += part.toString()
        return parts
      }
    }
  }
}

/** A DATE or DATE-TIME value from a calendar file. */
internal sealed interface IcsTime {
  data class Day(val date: LocalDate) : IcsTime

  data class At(val local: LocalDateTime, val zone: TimeZone, val form: Form) : IcsTime {
    /** The wall time in its zone, moved forward through a gap and the earlier of two in an overlap. */
    val zoned: ZonedTime get() = ZonedTime.of(local, zone)
    val instant: Instant get() = zoned.instant

    /** [instant] written in this value's zone and form, for keys and RDATEs. */
    fun sameForm(instant: Instant) = At(instant.toLocalDateTime(zone), zone, form)
  }

  enum class Form { Utc, Zoned, Floating }

  fun localDate(): LocalDate = when (this) {
    is Day -> date
    is At -> local.date
  }

  /** The same time of day on another date, in the same zone and form. */
  fun onDate(date: LocalDate): IcsTime = when (this) {
    is Day -> Day(date)
    is At -> copy(local = LocalDateTime(date, local.time))
  }

  /** When it starts. An all-day value starts at midnight in the device zone. */
  fun startInstant(deviceZone: TimeZone): Instant = when (this) {
    is Day -> date.startIn(deviceZone)
    is At -> instant
  }

  /** As RECURRENCE-ID writes it: yyyyMMdd, yyyyMMddTHHmmssZ or yyyyMMddTHHmmss. */
  fun key(): String = when (this) {
    is Day -> IcsDates.formatDate(date)
    is At -> IcsDates.formatDateTime(local) + if (form == Form.Utc) "Z" else ""
  }
}
