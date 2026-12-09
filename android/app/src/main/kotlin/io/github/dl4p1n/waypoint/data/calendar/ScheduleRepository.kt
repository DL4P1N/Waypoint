package io.github.dl4p1n.waypoint.data.calendar

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.CalendarLinks
import io.github.dl4p1n.waypoint.core.calendar.CalendarTyping
import io.github.dl4p1n.waypoint.core.calendar.Commitments
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.FetchOutcome
import io.github.dl4p1n.waypoint.core.calendar.FetchState
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.calendar.IcsParser
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.core.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.ScheduleForm
import io.github.dl4p1n.waypoint.core.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.WindowsZones
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.evening.ScheduleSource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A calendar as Settings lists it: its name, its host (never the link), and how the last read went. */
data class CalendarRow(val info: CalendarInfo, val status: String)

/** What a change said, with Undo when it can be taken back. */
class ScheduleReply(val text: String, val undo: (suspend () -> Unit)? = null, val ok: Boolean = true)

/**
 * The regular schedule and the calendar links: adding and deleting them, reading the links with the PC's rules, and
 * the commitments the rest of the app reads (Week, the top bar, Time to leave). The clock and zone are passed in.
 */
class ScheduleRepository(
  private val db: WaypointDatabase,
  private val links: LinkStore,
  private val fetcher: CalendarFetcher,
  rules: () -> GuessRules,
  zones: () -> WindowsZones,
  private val clock: () -> Instant = Instant::now,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ScheduleSource {
  private val rules by lazy(rules)
  private val parser by lazy { IcsParser(this.rules, zones()) }
  private val guesser by lazy { EventGuesser(this.rules) }
  private val reading = Mutex()

  private fun nowLocal(): LocalDateTime = LocalDateTime.ofInstant(clock(), zone())

  private fun moment(): String = Formats.storeMoment(nowLocal())!!

  // The regular schedule.

  fun observeEntries(): Flow<List<Pair<Long, ScheduleEntry>>> =
    db.regularSchedule().observeActive().map { rows -> rows.mapNotNull { row -> row.toEntry()?.let { row.id to it } } }

  suspend fun entry(id: Long): ScheduleEntry? = db.regularSchedule().find(id)?.takeIf { it.removedAt == null }?.toEntry()

  /** Saves a new entry, or changes entry [id]. The reply is the form's problem when it can't be saved. */
  suspend fun saveEntry(draft: ScheduleDraft, id: Long? = null): ScheduleReply {
    val dao = db.regularSchedule()
    val active = dao.active()
    ScheduleForm.problem(draft, active.count { it.id != id })?.let { return ScheduleReply(it, ok = false) }
    val entry = ScheduleForm.toEntry(draft, id?.toString() ?: "")
    val existing = id?.let { dao.find(it) }
    if (existing != null) {
      dao.update(
        existing.copy(
          name = entry.name,
          type = entry.type.name,
          place = entry.place,
          days = RegularEntryEntity.days(entry.days),
          startTime = Formats.storeTime(entry.start)!!,
          endTime = Formats.storeTime(entry.end)!!,
          travelMinutes = entry.travelMinutes,
          leaveAlerts = entry.leaveAlerts,
          planNight = entry.planNight,
          startsOn = entry.startsOn?.toString(),
          endsOn = entry.endsOn?.toString(),
        )
      )
    } else {
      dao.insert(
        RegularEntryEntity(
          name = entry.name,
          type = entry.type.name,
          place = entry.place,
          days = RegularEntryEntity.days(entry.days),
          startTime = Formats.storeTime(entry.start)!!,
          endTime = Formats.storeTime(entry.end)!!,
          travelMinutes = entry.travelMinutes,
          leaveAlerts = entry.leaveAlerts,
          planNight = entry.planNight,
          startsOn = entry.startsOn?.toString(),
          endsOn = entry.endsOn?.toString(),
          position = (active.maxOfOrNull { it.position } ?: -1) + 1,
          addedAt = moment(),
        )
      )
    }
    return ScheduleReply(ScheduleForm.saved(dao.active().size))
  }

  suspend fun deleteEntry(id: Long): ScheduleReply {
    val dao = db.regularSchedule()
    val row = dao.find(id) ?: return ScheduleReply("", ok = false)
    dao.remove(id, moment())
    return ScheduleReply(ScheduleForm.deleted(row.name), undo = { dao.restore(id) })
  }

  // Calendar links.

  var readLinks: Boolean
    get() = links.readLinks
    set(value) {
      links.readLinks = value
    }

  fun observeCalendars(): Flow<List<CalendarRow>> =
    combine(db.calendars().observeActive(), db.calendars().observeReads()) { calendars, reads ->
      val byId = reads.associateBy { it.calendarId }
      calendars.map { CalendarRow(it.toInfo(), status(byId[it.id])) }
    }

  /**
   * Adds a pasted link: it's read once straight away, and only kept when that worked, named from the calendar itself
   * or its host. The link goes in [links], never in the database or a message.
   */
  suspend fun addLink(text: String): ScheduleReply {
    if (text.isBlank()) return ScheduleReply(CalendarLinks.NO_LINK, ok = false)
    val link = CalendarLinks.clean(text) ?: return ScheduleReply(CalendarLinks.NOT_A_LINK, ok = false)
    val active = db.calendars().active()
    if (active.size >= CalendarLinks.MAX_CALENDARS) return ScheduleReply(CalendarLinks.TOO_MANY, ok = false)
    if (active.any { links.link(it.uid) == link }) return ScheduleReply(CalendarLinks.ALREADY_ADDED, ok = false)
    links.readLinks = true
    val now = clock()
    val fetched = withContext(Dispatchers.IO) { fetcher.fetch(link, FetchState(), now) }
    val body = fetched.body
    if (fetched.outcome == FetchOutcome.Failed || body == null) {
      return ScheduleReply("Couldn't read that link: ${fetched.state.lastError ?: "it didn't answer"}. Check it and try again.", ok = false)
    }
    val read = parser.read(body, zone(), now)
    val host = CalendarLinks.host(link)
    val uid = Sync.newUid()
    val name = CalendarLinks.defaultName(read.calendarName, host)
    val id =
      db.calendars().insert(
        CalendarEntity(
          name = name,
          host = host,
          usually = CalendarLinks.usuallyFor(host)?.name,
          position = (active.maxOfOrNull { it.position } ?: -1) + 1,
          addedAt = moment(),
          uid = uid,
        )
      )
    links.save(uid, link)
    val found = store(db.calendars().find(id)!!.toInfo(), read)
    db.calendars().saveRead(CalendarReadEntity.of(id, fetched.state, found, read.partialRepeats, now))
    return ScheduleReply(added(name, found))
  }

  private fun added(name: String, found: Int) =
    "Added $name with ${if (found == 1) "1 event" else "$found events"}. Waypoint reads it again every hour."

  /** Deletes a calendar and hides its events at once. Undo brings both back, done marks and all. */
  suspend fun deleteCalendar(id: Long): ScheduleReply {
    val row = db.calendars().find(id) ?: return ScheduleReply("", ok = false)
    db.calendars().remove(id, moment())
    return ScheduleReply(CalendarLinks.deleted(row.name), undo = { db.calendars().restore(id) })
  }

  /**
   * Reads every calendar that's due, or all of them with [force] (Refresh now). Nothing is fetched while the switch is
   * off or for a calendar with no link on this phone (one added on the PC). Returns how many were read.
   */
  suspend fun refresh(force: Boolean = false, only: Long? = null): Int =
    reading.withLock {
      if (!links.readLinks) return 0
      var count = 0
      for (calendar in db.calendars().active()) {
        if (only != null && calendar.id != only) continue
        val link = links.link(calendar.uid) ?: continue
        val previous = db.calendars().read(calendar.id)
        val state = previous?.toState() ?: FetchState()
        val now = clock()
        if (!force && !state.isDue(now)) continue
        val fetched = withContext(Dispatchers.IO) { fetcher.fetch(link, state, now) }
        count++
        var found = previous?.found ?: 0
        var partial = previous?.partial ?: false
        if (fetched.outcome == FetchOutcome.Changed && fetched.body != null) {
          val read = parser.read(fetched.body, zone(), now)
          found = store(calendar.toInfo(), read)
          partial = read.partialRepeats
        }
        db.calendars().saveRead(CalendarReadEntity.of(calendar.id, fetched.state, found, partial, now))
      }
      count
    }

  /**
   * Puts one read's occurrences in place with their types: ones still there keep their row and done mark, new ones
   * are added, and ones in the read's window that are gone are deleted. Rows before the window stay, so done
   * history isn't rewritten. Returns how many there are now.
   */
  private suspend fun store(calendar: CalendarInfo, read: io.github.dl4p1n.waypoint.core.calendar.IcsRead): Int {
    val typed = CalendarTyping.type(read.occurrences, calendar.forGuesser(), zone(), guesser)
    val windowStart = LocalDate.ofInstant(clock().minus(Duration.ofDays(IcsParser.WINDOW_DAYS_BEFORE)), zone())
    db.withTransaction {
      val dao = db.calendars()
      val existing = dao.occurrencesOf(calendar.id).associateBy { it.eventUid to it.occurrence }
      val keep = mutableSetOf<Long>()
      val inserts = mutableListOf<OccurrenceEntity>()
      val updates = mutableListOf<OccurrenceEntity>()
      for (t in typed) {
        val o = t.occurrence
        val row =
          OccurrenceEntity(
            calendarId = calendar.id,
            eventUid = o.uid,
            occurrence = o.occurrence,
            title = o.title,
            group = o.group,
            allDay = o.allDay,
            startAt = o.start?.toString(),
            endAt = o.end?.toString(),
            date = o.date.toString(),
            endDate = o.endDate?.toString(),
            location = o.location,
            repeats = o.repeats,
            type = t.type.name,
            guess = t.guess.name,
            confidence = t.confidence,
            typeSource = t.source.name.lowercase(),
          )
        val old = existing[o.uid to o.occurrence]
        if (old == null) inserts += row
        else {
          keep += old.id
          val changed = row.copy(id = old.id, done = old.done, doneAt = old.doneAt)
          if (changed != old) updates += changed
        }
      }
      val gone = existing.values.filter { it.id !in keep && !LocalDate.parse(it.date).isBefore(windowStart) }.map { it.id }
      if (gone.isNotEmpty()) gone.chunked(500).forEach { dao.deleteOccurrences(it) }
      if (updates.isNotEmpty()) dao.updateOccurrences(updates)
      if (inserts.isNotEmpty()) dao.insertOccurrences(inserts)
    }
    return typed.size
  }

  /** "Read at 10:42 AM", or why the last try didn't work and when it tries again. Never the link. */
  fun status(read: CalendarReadEntity?): String {
    if (read == null) return "Not read yet."
    val zone = zone()
    fun at(text: String?) = text?.let { Formats.time(LocalDateTime.ofInstant(Instant.parse(it), zone).toLocalTime()) }
    val events = if (read.found == 1) "1 event" else "${read.found} events"
    val partial = if (read.partial) " Some repeating events couldn't be read fully." else ""
    return if (read.lastError != null) {
      "Couldn't read it at ${at(read.triedAt) ?: at(read.checkedAt)}: " +
        "${read.lastError}. Waypoint keeps what it had and tries again at ${at(read.nextTryAt) ?: "the next hour"}."
    } else "Read at ${at(read.checkedAt)}. $events.$partial"
  }

  // Occurrences and commitments.

  /** Occurrences of calendars still in use that touch [first] to [last]. */
  fun observeOccurrences(first: LocalDate, last: LocalDate): Flow<List<StoredOccurrence>> =
    db.calendars().observeBetween(first.toString(), last.toString()).map { rows -> rows.map { it.toStored() } }

  suspend fun setDone(occurrence: StoredOccurrence, done: Boolean) = setDone(occurrence.id, done)

  suspend fun setDone(occurrenceId: Long, done: Boolean) {
    db.calendars().setDone(occurrenceId, done, if (done) moment() else null)
  }

  /**
   * Everything the user has to be at, from [from] on: the regular schedule and the calendars' classes, shifts,
   * appointments and exams. Typed items aren't here; callers add those they need.
   */
  fun observeCommitments(from: LocalDate): Flow<Commitments> =
    combine(observeEntries(), db.calendars().observeActive(), observeOccurrences(from.minusDays(1), from.plusDays(IcsParser.WINDOW_DAYS_AFTER + 1))) { entries, calendars, occurrences ->
      commitments(entries.map { it.second.copy(id = it.first.toString()) }, calendars.map { it.toInfo() }, occurrences)
    }

  /** The same, read once, for alarms and background work. */
  suspend fun commitmentsNow(zone: ZoneId = zone()): Commitments = readCommitments(zone).first

  /** Bedtime's and the briefing's read ("the night before a morning class or shift"): null while nothing is on. */
  override suspend fun commitments(zone: ZoneId): Commitments? = readCommitments(zone).let { (c, any) -> c.takeIf { any } }

  private suspend fun readCommitments(zone: ZoneId): Pair<Commitments, Boolean> {
    val from = LocalDateTime.ofInstant(clock(), zone).toLocalDate()
    val entries = db.regularSchedule().active().mapNotNull { row -> row.toEntry()?.copy(id = row.id.toString()) }
    val occurrences = db.calendars().occurrencesBetween(from.minusDays(1).toString(), from.plusDays(IcsParser.WINDOW_DAYS_AFTER + 1).toString()).map { it.toStored() }
    return commitments(entries, db.calendars().active().map { it.toInfo() }, occurrences, zone) to (entries.isNotEmpty() || occurrences.isNotEmpty())
  }

  fun commitments(entries: List<ScheduleEntry>, calendars: List<CalendarInfo>, occurrences: List<StoredOccurrence>, zone: ZoneId = zone()): Commitments {
    val byId = calendars.associateBy { it.id }
    return Commitments(entries, occurrences.mapNotNull { it.toCommitment(zone, byId[it.calendarId]) }, zone, rules)
  }
}
