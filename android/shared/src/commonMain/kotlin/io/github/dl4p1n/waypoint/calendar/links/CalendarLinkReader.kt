package io.github.dl4p1n.waypoint.calendar.links

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.calendar.toInfo
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarTooBigException
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.calendar.IcsParser
import io.github.dl4p1n.waypoint.core.calendar.IcsRead
import io.github.dl4p1n.waypoint.core.calendar.WindowsZones
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.CalendarReadEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

/**
 * A calendar as Settings lists it: its name, its host (never the link), and how the last read went. [readHere] is
 * whether this phone has its link; one without came from another device, which reads it.
 */
data class LinkedCalendar(val info: CalendarInfo, val status: String, val readHere: Boolean)

/** What a change said, with Undo when it can be taken back. */
class LinkReply(val text: String, val undo: (suspend () -> Unit)? = null, val ok: Boolean = true)

/**
 * Calendar links on a phone that uses the shared code (the iPhone): adding, naming and deleting them, reading them with
 * the PC's rules, and each calendar's own options. It is the Android app's ScheduleRepository for links, rule for rule,
 * on kotlinx-datetime: a link is read once when it's added and only kept when that worked; after that every hour at
 * most, when the app opens, comes back or gets a background refresh; nothing at all is fetched while "Read calendar
 * links" is off, or for a calendar this phone has no link for. The only addresses ever opened are the ones the user
 * pasted, and the ones those send Waypoint on to.
 *
 * A read puts the calendar's occurrences in calendar_occurrences, the table every page, reminder and summary reads,
 * keeping done marks and matches on the ones still there. A calendar the PC reads has no link here: its events come
 * through sync ([io.github.dl4p1n.waypoint.calendar.SyncedEvents], which leaves this phone's own calendars alone).
 */
class CalendarLinkReader(
  private val db: WaypointDatabase,
  private val links: LinkStore,
  private val fetcher: CalendarFetcher,
  private val rules: GuessRules,
  zones: WindowsZones,
  private val corrections: SeriesCorrections,
  private val now: () -> Instant,
  private val zone: () -> TimeZone,
  /** Moves a typed item to a new day, keeping its time and planning its reminders again (To do's own save). */
  private val itemMoved: (suspend (itemId: Long, date: LocalDate) -> Unit)? = null,
  /** Runs after reads and changes that the pages don't see by themselves (matching typed items to the new events). */
  private val afterChange: suspend () -> Unit = {},
) {
  private val parser = IcsParser(rules, zones)
  private val guesser = EventGuesser(rules)
  private val reading = Mutex()

  // The zone each calendar was last worked out in. One not read since the app started counts as the zone it started in.
  private val startedIn by lazy { zone().id }
  private val readIn = mutableMapOf<Long, String>()
  private val switch = MutableStateFlow(links.readLinks)
  private val linkChanges = MutableStateFlow(0)
  private val followed = MutableSharedFlow<List<FollowedItem>>(extraBufferCapacity = 16)

  /** Typed items a read moved with their calendar event, for To do's undo bar. */
  val follows: SharedFlow<List<FollowedItem>> = followed.asSharedFlow()

  private fun moment(): String = StoredForms.storeMoment(now().toLocalDateTime(zone()))!!

  /** The "Read calendar links" switch. Off stops every fetch and keeps what's here. */
  var readLinks: Boolean
    get() = links.readLinks
    set(value) {
      links.readLinks = value
      switch.value = value
    }

  /** The uids of the calendars this phone reads itself. */
  fun readHere(): Set<String> = links.uids()

  fun observeCalendars(): Flow<List<LinkedCalendar>> =
    combine(db.calendars().observeActive(), db.calendars().observeReads(), linkChanges) { calendars, reads, _ ->
      val byId = reads.associateBy { it.calendarId }
      calendars.map { row ->
        val here = links.link(row.uid) != null
        LinkedCalendar(row.toInfo(), if (here) status(byId[row.id], links.note(row.uid)) else CalendarLinks.FROM_PC, here)
      }
    }

  /**
   * Adds a pasted link: it's read once straight away, and only kept when that worked, named from the calendar itself
   * or its host. The link goes in [links], never in the database or a message.
   */
  suspend fun addLink(text: String): LinkReply {
    if (text.isBlank()) return LinkReply(CalendarLinks.NO_LINK, ok = false)
    val link = CalendarLinks.clean(text) ?: return LinkReply(CalendarLinks.NOT_A_LINK, ok = false)
    val active = db.calendars().active()
    if (active.size >= CalendarLinks.MAX_CALENDARS) return LinkReply(CalendarLinks.TOO_MANY, ok = false)
    if (active.any { links.link(it.uid) == link }) return LinkReply(CalendarLinks.ALREADY_ADDED, ok = false)
    readLinks = true
    val at = now()
    val fetched = fetcher.fetch(link, FetchState(), at)
    val body = fetched.body
    if (fetched.outcome == FetchOutcome.Failed || body == null) return LinkReply(CalendarLinks.couldNotRead(fetched.state.lastError), ok = false)
    val read =
      when (val parsed = parse(body, at)) {
        is Parsed.Failed -> return LinkReply("Couldn't read that link: ${parsed.reason}.", ok = false)
        is Parsed.Read -> parsed.read
      }
    val host = CalendarLinks.host(link)
    val uid = Sync.newUid()
    val name = CalendarLinks.defaultName(read.calendarName, host)
    val id =
      db.calendars().insert(
        CalendarEntity(name = name, host = host, usually = CalendarLinks.usuallyFor(host)?.name, position = (active.maxOfOrNull { it.position } ?: -1) + 1, addedAt = moment(), uid = uid)
      )
    links.save(uid, link)
    links.keepNote(uid, read.zoneNote())
    linkChanges.value++
    val found = store(db.calendars().find(id)!!.toInfo(), read, at)
    readIn[id] = zone().id
    db.calendars().saveRead(readRow(id, fetched.state, found, read.partialRepeats, at))
    afterChange()
    return LinkReply(CalendarLinks.added(name, found))
  }

  private sealed interface Parsed {
    class Read(val read: IcsRead) : Parsed

    /** [reason] fits after "Couldn't read it at 10:42 AM:". */
    class Failed(val reason: String) : Parsed
  }

  /**
   * Works out a downloaded calendar, off the main thread. One that's too big, or that trips the reader, is a failed
   * read: the events already stored stay, and a bad calendar can't take the app down each time it opens.
   */
  private suspend fun parse(body: String, at: Instant): Parsed =
    withContext(Dispatchers.Default) {
      try {
        Parsed.Read(parser.read(body, zone(), at))
      } catch (e: CancellationException) {
        throw e
      } catch (tooBig: CalendarTooBigException) {
        Parsed.Failed(tooBig.message!!)
      } catch (_: RuntimeException) {
        Parsed.Failed("what it sent isn't a calendar Waypoint can read")
      }
    }

  /** Deletes a calendar and hides its events at once. Undo brings both back, done marks and all. */
  suspend fun deleteCalendar(id: Long): LinkReply {
    val row = db.calendars().find(id) ?: return LinkReply("", ok = false)
    db.calendars().remove(id, moment())
    afterChange()
    return LinkReply(CalendarLinks.deleted(row.name), undo = {
      db.calendars().restore(id)
      afterChange()
    })
  }

  /**
   * Forgets the links of calendars that are gone for good: deleted here before this launch (so Undo is no longer on
   * offer), or deleted on another device. Run when the app starts.
   */
  suspend fun forgetDeleted() {
    val active = db.calendars().active().map { it.uid }.toSet()
    val gone = links.uids().filter { it !in active }
    gone.forEach(links::forget)
    if (gone.isNotEmpty()) linkChanges.value++
  }

  /**
   * Reads every calendar that's due, or all of them with [force] (Refresh now). Nothing is fetched while the switch is
   * off or for a calendar with no link on this phone (one added on the PC). Returns how many were read.
   */
  suspend fun refresh(force: Boolean = false, only: Long? = null): Int =
    reading.withLock {
      if (!links.readLinks) return 0
      var count = 0
      val changes = mutableListOf<DateChange>()
      for (calendar in db.calendars().active()) {
        if (only != null && calendar.id != only) continue
        val link = links.link(calendar.uid) ?: continue
        val previous = db.calendars().read(calendar.id)
        val state = previous?.toState() ?: FetchState()
        val at = now()
        if (!force && !state.isDue(at)) continue
        // The first read of a day asks for the whole calendar, so repeats are worked out again for the moved window.
        // So does the first one in another time zone, as the days events are kept under go by the zone.
        val zoneNow = zone()
        val sameDay = state.changedAt?.toLocalDateTime(zoneNow)?.date == at.toLocalDateTime(zoneNow).date
        val worked = sameDay && (readIn[calendar.id] ?: startedIn) == zoneNow.id
        val fetched = fetcher.fetch(link, if (worked) state else state.copy(etag = null, lastModified = null, bodyHash = null), at)
        count++
        var found = previous?.found ?: 0
        var partial = previous?.partial ?: false
        var outcome = fetched.state
        if (fetched.outcome == FetchOutcome.Changed && fetched.body != null) {
          when (val parsed = parse(fetched.body, at)) {
            // Nothing was stored, so the next read mustn't take the same body as already handled.
            is Parsed.Failed -> outcome = state.failed(at, parsed.reason)
            is Parsed.Read ->
              if (parsed.read.occurrences.isEmpty() && found > 0) {
                // A calendar can come back empty by mistake, and clearing it would lose every check-off. found is 0 from
                // here on, so a second empty read in a row clears it, and nothing is kept that would let that read
                // count as unchanged. As on the PC.
                found = 0
                partial = false
                outcome = outcome.copy(etag = null, lastModified = null, bodyHash = null)
                links.keepNote(calendar.uid, IcsRead.EMPTY_NOTE)
              } else {
                found = store(calendar.toInfo(), parsed.read, at, changes)
                partial = parsed.read.partialRepeats
                readIn[calendar.id] = zoneNow.id
                links.keepNote(calendar.uid, parsed.read.zoneNote())
              }
          }
        }
        db.calendars().saveRead(readRow(calendar.id, outcome, found, partial, at))
      }
      follow(changes)
      if (count > 0) afterChange()
      count
    }

  /**
   * Puts one read's occurrences in place with their types: ones still there keep their row and done mark, new ones
   * are added, and ones in the read's window that are gone are deleted. Rows before the window stay, so done
   * history isn't rewritten. Returns how many there are now.
   */
  private suspend fun store(calendar: CalendarInfo, read: IcsRead, at: Instant, changes: MutableList<DateChange> = mutableListOf()): Int {
    val zone = zone()
    val userRules = db.typeRules().liveFor(calendar.id).mapNotNull { it.toRule() }
    val typed = withContext(Dispatchers.Default) { CalendarTyping.type(read.occurrences, calendar.forGuesser(), zone, guesser, userRules) }
    // By the moment, as the reader does: on the day an event turns 30 days old the file may still have it.
    val windowStart = at - IcsParser.WINDOW_DAYS_BEFORE.days
    fun startOf(row: OccurrenceEntity) = row.startAt?.let(Instant::parse) ?: LocalDate.parse(row.date).atStartOfDayIn(zone)
    val rows =
      typed.map { t ->
        val o = t.occurrence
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
          hidden = t.hidden,
        )
      }
    val renamed = db.useWriterConnection { connection ->
      connection.immediateTransaction {
        val dao = db.calendars()
        val existing = dao.occurrencesOf(calendar.id).associateBy { it.eventUid to it.occurrence }
        // A read cut off at its limit says nothing from the last event it kept on: what's stored from there stays.
        val cut = read.cutAt(zone)
        val inRead = rows.map { it.eventUid to it.occurrence }.toSet()
        val missing = existing.values.filter { (it.eventUid to it.occurrence) !in inRead && startOf(it) >= windowStart && (cut == null || startOf(it) < cut) }
        val carried = NewEventIds.of(rows, existing.keys, missing)
        val keep = mutableSetOf<Long>()
        val inserts = mutableListOf<OccurrenceEntity>()
        val updates = mutableListOf<OccurrenceEntity>()
        for (row in rows) {
          val key = row.eventUid to row.occurrence
          val old = existing[key] ?: carried.rows[key]
          if (old == null) inserts += row
          else {
            keep += old.id
            val changed = row.copy(id = old.id, done = old.done, doneAt = old.doneAt, matchedItemId = old.matchedItemId, matchSource = old.matchSource, itemStays = old.itemStays)
            if (changed != old) updates += changed
            // The calendar moved an event a typed item stands in for: the item may follow (plan 2.5).
            val item = old.matchedItemId
            if (item != null && old.matchSource == OccurrenceEntity.MATCH_AUTO && !old.itemStays && old.date != row.date) {
              changes += DateChange(item, calendar.name, LocalDate.parse(old.date), LocalDate.parse(row.date))
            }
          }
        }
        val gone = missing.map { it.id }.filter { it !in keep }
        if (gone.isNotEmpty()) gone.chunked(500).forEach { dao.deleteOccurrences(it) }
        if (updates.isNotEmpty()) dao.updateOccurrences(updates)
        if (inserts.isNotEmpty()) dao.insertOccurrences(inserts)
        carried.renamed
      }
    }
    if (renamed.isNotEmpty()) corrections.moveRules(calendar.id, renamed)
    return typed.size
  }

  /**
   * Moves the typed items that follow their calendar event to its new date (plan 2.5): open ones, not repeating, that
   * are still on the event's old date, so the user never moved them. The undo bar on To do hears of them.
   */
  private suspend fun follow(changes: List<DateChange>) {
    if (changes.isEmpty()) return
    val items =
      db.calendars().followItems(changes.map { it.itemId }.distinct()).associate { row ->
        row.id to FollowItemState(row.id, row.title, row.dueDate?.let(LocalDate::parse), row.done, row.canceled, row.recurrence != null)
      }
    val follows = CalendarFollow.follows(changes, items)
    follows.forEach { moveItem(it.itemId, it.to) }
    if (follows.isNotEmpty()) followed.tryEmit(follows)
  }

  /** Undo on the bar: each item goes back to its old date and keeps it, so no read moves it with its event again. */
  suspend fun keepDates(follows: List<FollowedItem>) {
    for (follow in follows) {
      db.calendars().keepItemDate(follow.itemId)
      moveItem(follow.itemId, follow.from)
    }
  }

  private suspend fun moveItem(itemId: Long, date: LocalDate) {
    val move = itemMoved
    if (move != null) move(itemId, date)
    else db.items().find(itemId)?.let { db.items().update(it.copy(dueDate = date.toString(), uid = "", changedAt = "")) }
  }

  /** "Read at 10:42 AM" with what [note] adds, or why the last try didn't work and when it tries again. Never the link. */
  fun status(read: CalendarReadEntity?, note: String? = null): String {
    if (read == null) return CalendarLinks.NOT_READ
    val zone = zone()
    fun at(text: String?) = text?.let { TodoWords.time(Instant.parse(it).toLocalDateTime(zone).time) }
    val events = if (read.found == 1) "1 event" else "${read.found} events"
    val partial = if (read.partial) " Some repeating events couldn't be read fully." else ""
    return if (read.lastError != null) {
      "Couldn't read it at ${at(read.triedAt) ?: at(read.checkedAt)}: " +
        "${read.lastError}. Waypoint keeps what it had and tries again at ${at(read.nextTryAt) ?: "the next hour"}."
    } else "Read at ${at(read.checkedAt)}. $events.${note?.let { " $it" }.orEmpty()}$partial"
  }

  /**
   * Saves a calendar's name, Usually, Minutes to get there, Reminders and Time to leave. They sync. A new Usually has
   * a calendar this phone reads read again, so its events are typed again; one the PC reads is typed again there.
   */
  suspend fun saveOptions(calendarId: Long, nameText: String, usually: EventType?, travelText: String, reminders: Boolean, leaveAlerts: Boolean): LinkReply {
    val name = nameText.trim().take(CalendarLinks.MAX_NAME)
    if (name.isEmpty()) return LinkReply(CalendarLinks.NO_NAME, ok = false)
    val travel = CalendarCorrections.travel(travelText) ?: return LinkReply(CalendarCorrections.TRAVEL_PROBLEM, ok = false)
    val row = db.calendars().find(calendarId) ?: return LinkReply("", ok = false)
    val changed = row.copy(name = name, usually = usually?.name, travelMinutes = travel, reminders = reminders, leaveAlerts = leaveAlerts)
    if (changed != row) db.calendars().update(changed.copy(changedAt = ""))
    if (row.usually != changed.usually) readAgain(calendarId)
    afterChange()
    return LinkReply(CalendarCorrections.saved(name))
  }

  /** Reads a calendar again from scratch, with what was read last forgotten, so its typing is worked out again. */
  suspend fun readAgain(calendarId: Long) {
    val calendar = db.calendars().find(calendarId) ?: return
    if (links.link(calendar.uid) == null) return
    db.calendars().forgetRead(calendarId)
    runCatching { refresh(force = true, only = calendarId) }.onFailure { if (it is CancellationException) throw it }
  }

  /**
   * Sync wrote rows from another device (table/uid keys). Rules that came for a calendar this phone reads apply
   * straight away, and one that changed (its Usually, say) or got rules is read again in full, as on Android.
   */
  suspend fun afterSync(written: List<String>) {
    val calendars = mutableSetOf<Long>()
    for (key in written) {
      val uid = key.substringAfter('/')
      when (key.substringBefore('/')) {
        "calendar_type_rules" -> db.typeRules().findByUid(uid)?.let { calendars += it.calendarId }
        "calendars" -> db.calendars().findByUid(uid)?.takeIf { it.removedAt == null }?.let { calendars += it.id }
      }
    }
    for (id in calendars) {
      val calendar = db.calendars().find(id) ?: continue
      if (links.link(calendar.uid) == null) continue
      corrections.applyNow(id)
      readAgain(id)
    }
  }

  private fun CalendarReadEntity.toState() =
    FetchState(etag, lastModified, bodyHash, checkedAt?.let(Instant::parse), contentChangedAt?.let(Instant::parse), lastError, failures, nextTryAt?.let(Instant::parse))

  private fun readRow(calendarId: Long, state: FetchState, found: Int, partial: Boolean, triedAt: Instant) =
    CalendarReadEntity(
      calendarId,
      state.etag,
      state.lastModified,
      state.bodyHash,
      state.checkedAt?.toString(),
      state.changedAt?.toString(),
      state.lastError,
      state.failures,
      state.nextTryAt?.toString(),
      found,
      partial,
      triedAt.toString(),
    )
}
