package io.github.dl4p1n.waypoint.data.calendar

import kotlinx.datetime.toJavaLocalDate
import kotlin.time.toJavaInstant
import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import kotlinx.datetime.toKotlinTimeZone
import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarFollow
import io.github.dl4p1n.waypoint.core.calendar.DateChange
import io.github.dl4p1n.waypoint.core.calendar.FollowItemState
import io.github.dl4p1n.waypoint.core.calendar.FollowedItem
import io.github.dl4p1n.waypoint.core.StandIn
import io.github.dl4p1n.waypoint.core.TodoFilters
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarLinks
import io.github.dl4p1n.waypoint.core.calendar.CalendarMatching
import io.github.dl4p1n.waypoint.core.calendar.CalendarReminder
import io.github.dl4p1n.waypoint.core.calendar.CalendarReminders
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HiddenSeries
import io.github.dl4p1n.waypoint.core.calendar.MatchEvent
import io.github.dl4p1n.waypoint.core.calendar.MatchItem
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.core.calendar.UnsureRow
import io.github.dl4p1n.waypoint.core.calendar.UnsureSeries
import io.github.dl4p1n.waypoint.core.ItemKind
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A calendar as Settings lists it: its name, its host (never the link), and how the last read went. */
data class CalendarRow(val info: CalendarInfo, val status: String)

/**
 * What a change said, with Undo when it can be taken back, and [also] when the same change can go further (a
 * correction's "Also for 2 like it").
 */
class ScheduleReply(val text: String, val undo: (suspend () -> Unit)? = null, val ok: Boolean = true, val also: AlsoAction? = null)

/** A second action on a reply's bar, which says what it did in a reply of its own. */
class AlsoAction(val label: String, val run: suspend () -> ScheduleReply)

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
  /** Where a calendar is read again after a correction, so the reply comes at once. Null reads it before replying. */
  private val background: CoroutineScope? = null,
  /** Done or open again on a typed item, for Done on a calendar event that shows as one (plan 2.5). */
  private val itemDone: suspend (itemId: Long, done: Boolean) -> Unit = { _, _ -> },
  /**
   * Moves a typed item to a new day, keeping its time, for an item that follows its calendar event (plan 2.5). The
   * app passes To do's own Move, which moves its reminders too.
   */
  private val itemMoved: (suspend (itemId: Long, date: LocalDate) -> Unit)? = null,
) : ScheduleSource {
  private val rules by lazy(rules)
  private val parser by lazy { IcsParser(this.rules, zones()) }
  private val guesser by lazy { EventGuesser(this.rules) }
  private val matching by lazy { CalendarMatching(guesser) }
  private val reading = Mutex()
  private val matchingLock = Mutex()

  private val followed = MutableSharedFlow<List<FollowedItem>>(extraBufferCapacity = 16)

  /** Typed items each read moved with their calendar event, for To do's undo bar. */
  val follows: SharedFlow<List<FollowedItem>> = followed.asSharedFlow()

  /** The guesser's threshold: a guess under it is unsure (Check these). */
  val threshold: Int get() = rules.threshold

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
    val read = parser.read(body, zone().toKotlinTimeZone(), now.toKotlinInstant())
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
    matchTypedItems()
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
      val changes = mutableListOf<DateChange>()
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
          val read = parser.read(fetched.body, zone().toKotlinTimeZone(), now.toKotlinInstant())
          found = store(calendar.toInfo(), read, changes)
          partial = read.partialRepeats
        }
        db.calendars().saveRead(CalendarReadEntity.of(calendar.id, fetched.state, found, partial, now))
      }
      follow(changes)
      if (count > 0) matchTypedItems()
      count
    }

  /**
   * Puts one read's occurrences in place with their types: ones still there keep their row and done mark, new ones
   * are added, and ones in the read's window that are gone are deleted. Rows before the window stay, so done
   * history isn't rewritten. Returns how many there are now.
   */
  private suspend fun store(calendar: CalendarInfo, read: io.github.dl4p1n.waypoint.core.calendar.IcsRead, changes: MutableList<DateChange> = mutableListOf()): Int {
    val userRules = db.typeRules().liveFor(calendar.id).mapNotNull { it.toRule() }
    val typed = CalendarTyping.type(read.occurrences, calendar.forGuesser(), zone(), guesser, userRules)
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
            // Written by java.time, as before the reader moved to shared code, so stored and synced text stays the same.
            startAt = o.start?.toJavaInstant()?.toString(),
            endAt = o.end?.toJavaInstant()?.toString(),
            date = o.date.toJavaLocalDate().toString(),
            endDate = o.endDate?.toJavaLocalDate()?.toString(),
            location = o.location,
            repeats = o.repeats,
            type = t.type.name,
            guess = t.guess.name,
            confidence = t.confidence,
            typeSource = t.source.name.lowercase(),
            hidden = t.hidden,
          )
        val old = existing[o.uid to o.occurrence]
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
      val gone = existing.values.filter { it.id !in keep && !LocalDate.parse(it.date).isBefore(windowStart) }.map { it.id }
      if (gone.isNotEmpty()) gone.chunked(500).forEach { dao.deleteOccurrences(it) }
      if (updates.isNotEmpty()) dao.updateOccurrences(updates)
      if (inserts.isNotEmpty()) dao.insertOccurrences(inserts)
    }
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
    else db.items().find(itemId)?.let { db.items().update(it.copy(dueDate = date.toString())) }
  }

  /** Each typed item that stands in for a calendar event, with that event's calendar and group, for the filters. */
  fun observeStandIns(): Flow<Map<Long, StandIn>> = db.calendars().observeStandIns().map(TodoFilters::standIns)

  /**
   * Whether To do says "Nothing from your calendars in the next 7 days.": a calendar in use has been read on this
   * phone, and nothing in any calendar in use touches [today] to six days on.
   */
  fun observeQuietWeek(today: LocalDate): Flow<Boolean> =
    combine(db.calendars().observeActive(), db.calendars().observeReads(), db.calendars().observeBetween(today.toString(), today.plusDays(CalendarFollow.WEEK_DAYS - 1).toString())) {
      calendars,
      reads,
      occurrences ->
      val read = reads.filter { it.checkedAt != null }.map { it.calendarId }.toSet()
      val readable = calendars.count { it.id in read && links.link(it.uid) != null }
      CalendarFollow.quietWeek(readable, occurrences.map { LocalDate.parse(it.date) to it.endDate?.let(LocalDate::parse) }, today)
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
    // Done on either side of a match marks both.
    db.calendars().occurrence(occurrenceId)?.takeIf { it.matchSource == OccurrenceEntity.MATCH_AUTO }?.matchedItemId?.let { itemDone(it, done) }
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

  // Corrections (docs/general-calendar-plan.md 3.4).

  private fun stem(title: String) = guesser.titleStem(title)

  /** What is this?: every occurrence of [occurrenceId]'s series is [type] from now on, or hidden when [type] is null. */
  suspend fun correct(occurrenceId: Long, type: EventType?): ScheduleReply {
    val o = db.calendars().occurrence(occurrenceId) ?: return ScheduleReply("", ok = false)
    return correct(o.calendarId, o.eventUid, o.title, type)
  }

  /** The same from Check these, for one series of a calendar. */
  suspend fun correctSeries(calendarId: Long, eventUid: String, type: EventType?): ScheduleReply {
    val o = db.calendars().occurrencesOf(calendarId).firstOrNull { it.eventUid == eventUid } ?: return ScheduleReply("", ok = false)
    return correct(calendarId, eventUid, o.title, type)
  }

  private suspend fun correct(calendarId: Long, eventUid: String, title: String, type: EventType?): ScheduleReply {
    val before = db.calendars().occurrencesOf(calendarId)
    val undoRule = saveRule(calendarId, TypeRuleScope.Series, eventUid, type, title)
    applyNow(calendarId)
    afterChange()
    val text = if (type == null) CalendarCorrections.hid(title) else CalendarCorrections.typed(title, type)
    val undo: suspend () -> Unit = {
      undoRule()
      restore(before)
      afterChange()
    }
    val like = CalendarCorrections.likeIt(before.map { it.toTyping() }, eventUid, ::stem)
    val also = if (like > 0) AlsoAction(CalendarCorrections.alsoFor(like)) { alsoLikeIt(calendarId, stem(title), title, type, like) } else null
    return ScheduleReply(text, undo, also = also)
  }

  /** Also for N like it: a title rule, so every series with the same title stem is [type] too, or hidden. */
  private suspend fun alsoLikeIt(calendarId: Long, stem: String, title: String, type: EventType?, count: Int): ScheduleReply {
    val before = db.calendars().occurrencesOf(calendarId)
    val undoRule = saveRule(calendarId, TypeRuleScope.Title, stem, type, title)
    applyNow(calendarId)
    afterChange()
    val text = if (type == null) CalendarCorrections.moreHid(count) else CalendarCorrections.moreTyped(count, type)
    return ScheduleReply(text, undo = {
      undoRule()
      restore(before)
      afterChange()
    })
  }

  /**
   * Saves a rule for [type], or one that hides when [type] is null, and gives what puts the rule back as it was. A
   * rule that's there already is changed, so two devices' corrections of one series stay one rule.
   */
  private suspend fun saveRule(calendarId: Long, scope: TypeRuleScope, key: String, type: EventType?, title: String): suspend () -> Unit {
    val dao = db.typeRules()
    val name = TypeRuleEntity.scopeOf(scope)
    val previous = dao.find(calendarId, name, key)
    if (previous == null) {
      val id =
        dao.insert(
          TypeRuleEntity(calendarId = calendarId, scope = name, key = key, type = type?.name, hidden = type == null, title = title, createdAt = moment())
        )
      return { dao.find(id)?.let { dao.update(it.copy(removedAt = moment(), changedAt = "")) } }
    }
    val wasLive = previous.removedAt == null
    dao.update(
      previous.copy(
        type = type?.name ?: previous.type.takeIf { wasLive },
        hidden = type == null,
        remindBefore = previous.remindBefore.takeIf { wasLive },
        title = title,
        removedAt = null,
        changedAt = "",
      )
    )
    return { dao.find(previous.id)?.let { now -> dao.update(previous.copy(uid = now.uid, changedAt = "")) } }
  }

  /** Puts rows back as they were typed in [rows], for Undo. */
  private suspend fun restore(rows: List<OccurrenceEntity>) {
    val now = db.calendars().occurrencesOf(rows.firstOrNull()?.calendarId ?: return).associateBy { it.id }
    val back = rows.mapNotNull { old -> now[old.id]?.let { current -> current.withTyping(old.toTyping()).takeIf { it != current } } }
    if (back.isNotEmpty()) db.calendars().updateOccurrences(back)
  }

  /** Applies a calendar's live rules to the occurrences it has, straight away, as the next read would. */
  suspend fun applyNow(calendarId: Long) {
    val live = db.typeRules().liveFor(calendarId).mapNotNull { it.toRule() }
    db.withTransaction {
      val rows = db.calendars().occurrencesOf(calendarId)
      val typed = CalendarCorrections.apply(rows.map { it.toTyping() }, live, ::stem, rules.userRules)
      val changed = rows.zip(typed).mapNotNull { (row, t) -> row.withTyping(t).takeIf { it != row } }
      if (changed.isNotEmpty()) db.calendars().updateOccurrences(changed)
    }
  }

  /** Reads a calendar again from scratch, with what was read last forgotten, so its typing is worked out again. */
  suspend fun readAgain(calendarId: Long) {
    db.calendars().forgetRead(calendarId)
    val run: suspend () -> Unit = {
      runCatching { refresh(force = true, only = calendarId) }
      afterChange()
    }
    val scope = background
    if (scope != null) scope.launch { run() } else run()
  }

  /** Something that changes reminders or Time to leave happened: the alarm follows. */
  var afterChange: suspend () -> Unit = {}

  /**
   * Sync wrote rows from the PC (table/uid keys). Rules that came for a calendar apply straight away, and a calendar
   * that changed (its Usually, say) or got rules is read again in full.
   */
  suspend fun afterSync(written: List<String>) {
    val calendars = mutableSetOf<Long>()
    for (key in written) {
      val table = key.substringBefore('/')
      val uid = key.substringAfter('/')
      when (table) {
        "calendar_type_rules" -> db.typeRules().findByUid(uid)?.let { calendars += it.calendarId }
        "calendars" -> db.calendars().findByUid(uid)?.takeIf { it.removedAt == null }?.let { calendars += it.id }
      }
    }
    for (id in calendars) {
      applyNow(id)
      readAgain(id)
    }
  }

  /** Check these: series Waypoint wasn't sure about, one line each. */
  fun observeUnsure(): Flow<List<UnsureSeries>> {
    val today = LocalDateTime.ofInstant(clock(), zone()).toLocalDate()
    return combine(db.calendars().observeUnsure(threshold, today.toString()), db.calendars().observeActive()) { rows, calendars ->
      val names = calendars.associate { it.id to it.name }
      CalendarCorrections.unsure(
        rows.mapNotNull { o ->
          val name = names[o.calendarId] ?: return@mapNotNull null
          val stored = o.toStored()
          val last = stored.days().last()
          UnsureRow(o.calendarId, name, o.eventUid, o.title, last.toKotlinLocalDate(), stored.guess, o.confidence, stored.typeSource, o.hidden)
        },
        today.toKotlinLocalDate(),
        threshold,
      )
    }
  }

  /** Hidden: each live hidden rule of a calendar in use, by the title the user saw. */
  fun observeHidden(): Flow<List<HiddenSeries>> =
    combine(db.typeRules().observeHidden(), db.calendars().observeActive()) { rules, calendars -> rules to calendars.associate { it.id to it.name } }
      .map { (rules, names) ->
        rules.mapNotNull { rule ->
          val name = names[rule.calendarId] ?: return@mapNotNull null
          HiddenSeries(rule.id, rule.calendarId, ruleTitle(rule), name)
        }
      }

  private suspend fun ruleTitle(rule: TypeRuleEntity): String {
    rule.title?.takeIf { it.isNotBlank() }?.let { return it }
    val rows = db.calendars().occurrencesOf(rule.calendarId)
    val row = if (rule.scope == TypeRuleEntity.SERIES) rows.firstOrNull { it.eventUid == rule.key } else rows.firstOrNull { stem(it.title) == rule.key }
    return row?.title ?: rule.key
  }

  /** Show again: the series shows once more, and its calendar is read again. A rule left with nothing to do goes. */
  suspend fun showAgain(ruleId: Long): ScheduleReply {
    val dao = db.typeRules()
    val rule = dao.find(ruleId) ?: return ScheduleReply("", ok = false)
    val title = ruleTitle(rule)
    if (rule.type == null && rule.remindBefore == null) dao.update(rule.copy(hidden = false, removedAt = moment(), changedAt = ""))
    else dao.update(rule.copy(hidden = false, changedAt = ""))
    applyNow(rule.calendarId)
    afterChange()
    readAgain(rule.calendarId)
    return ScheduleReply(CalendarCorrections.showsAgain(title))
  }

  // A calendar's own options.

  /**
   * Saves Usually, Minutes to get there, Reminders and Time to leave for one calendar. A new Usually type has the
   * calendar read again, so its events are typed again.
   */
  suspend fun saveOptions(calendarId: Long, usually: EventType?, travelText: String, reminders: Boolean, leaveAlerts: Boolean): ScheduleReply {
    val travel = CalendarCorrections.travel(travelText) ?: return ScheduleReply(CalendarCorrections.TRAVEL_PROBLEM, ok = false)
    val row = db.calendars().find(calendarId) ?: return ScheduleReply("", ok = false)
    val changed = row.copy(usually = usually?.name, travelMinutes = travel, reminders = reminders, leaveAlerts = leaveAlerts)
    if (changed != row) db.calendars().update(changed.copy(changedAt = ""))
    afterChange()
    if (row.usually != changed.usually) readAgain(calendarId)
    return ScheduleReply(CalendarCorrections.saved(row.name))
  }

  // Typed items and calendar events that are the same (plan 2.5).

  /** The typed items that stand in for a calendar event, for Not the same in their menu. */
  fun observeMatchedItems(): Flow<Set<Long>> = db.calendars().observeMatchedItems().map { it.toSet() }

  /**
   * Matches open typed items to calendar events they're the same as, so To do and Week show one row: the typed one.
   * A match whose item went (deleted or canceled) is let go, and Done on the typed item marks the event too. Run
   * after each read and whenever the items change.
   */
  suspend fun matchTypedItems() {
    matchingLock.withLock {
      val dao = db.calendars()
      val matched = dao.matched()
      if (matched.isNotEmpty()) {
        val states = matched.mapNotNull { it.matchedItemId }.distinct().chunked(500).flatMap { dao.itemStates(it) }.associateBy { it.id }
        for (o in matched) {
          val state = o.matchedItemId?.let { states[it] }
          if (state == null || state.canceled) dao.clearMatch(o.id)
          else if (state.done != o.done) dao.setDone(o.id, state.done, if (state.done) moment() else null)
        }
      }
      val today = LocalDateTime.ofInstant(clock(), zone()).toLocalDate()
      val from = today.minusDays(CalendarMatching.MATCH_DAYS_BACK).toString()
      val items =
        dao.openItems(from).mapNotNull { row ->
          val kind = ItemKind.entries.firstOrNull { it.name == row.kind } ?: return@mapNotNull null
          MatchItem(row.id, kind, row.title, LocalDate.parse(row.dueDate), Formats.readTime(row.dueTime))
        }
      if (items.isEmpty()) return@withLock
      val zone = zone()
      val events =
        dao.matchable(from).mapNotNull { o ->
          val type = EventType.entries.firstOrNull { it.name == o.type } ?: return@mapNotNull null
          val start = o.startAt?.let { Instant.parse(it).atZone(zone) }
          MatchEvent(o.id, type, o.title, start?.toLocalDate() ?: LocalDate.parse(o.date), start?.toLocalTime())
        }
      for ((eventId, itemId) in matching.match(items, events)) dao.setMatch(eventId, itemId)
    }
  }

  /** Not the same: the typed item and the calendar event show on their own, for good. Null when they weren't matched. */
  suspend fun notTheSame(itemId: Long, title: String): ScheduleReply? {
    if (db.calendars().refuseMatch(itemId) == 0) return null
    afterChange()
    return ScheduleReply(CalendarCorrections.notTheSame(title))
  }

  // Reminders by type (plan 2.7).

  /** Every calendar reminder from yesterday to two weeks ahead, past ones too, for the alarm and the notifications. */
  suspend fun remindersNow(zone: ZoneId = zone()): List<CalendarReminder> {
    val today = LocalDateTime.ofInstant(clock(), zone).toLocalDate()
    val occurrences = db.calendars().occurrencesBetween(today.minusDays(1).toString(), today.plusDays(REMINDER_DAYS_AHEAD).toString()).map { it.toStored() }
    val calendars = db.calendars().active().associate { it.id to it.toInfo() }
    val rules = calendars.keys.associateWith { id -> db.typeRules().liveFor(id).filter { it.remindBefore != null }.mapNotNull { it.toRule() } }
    val withChoice = occurrences.map { o ->
      val chosen = rules[o.calendarId]?.takeIf { it.isNotEmpty() }?.let { CalendarReminders.remindBefore(o.eventUid, o.title, it, ::stem) }
      if (chosen != null) o.copy(remindBefore = chosen) else o
    }
    return CalendarReminders.planAll(withChoice, calendars, zone, threshold)
  }

  // Remind me before (plan 2.7).

  /** The series' own Remind me before, for the menu's No reminder. Null when it has none. */
  suspend fun seriesRemindBefore(occurrenceId: Long): Int? {
    val o = db.calendars().occurrence(occurrenceId) ?: return null
    return db.typeRules().find(o.calendarId, TypeRuleEntity.SERIES, o.eventUid)?.takeIf { it.live }?.remindBefore
  }

  /**
   * Remind me before for every occurrence of [occurrenceId]'s series: [minutes] before (or the evening before with
   * [CalendarCorrections.EVENING_BEFORE]), or no reminder with null. The series rule keeps its type and hidden; a rule
   * left with nothing to do goes. Undo puts the rule back as it was.
   */
  suspend fun remindBefore(occurrenceId: Long, minutes: Int?): ScheduleReply {
    val o = db.calendars().occurrence(occurrenceId) ?: return ScheduleReply("", ok = false)
    val dao = db.typeRules()
    val previous = dao.find(o.calendarId, TypeRuleEntity.SERIES, o.eventUid)
    val undo: suspend () -> Unit
    if (previous == null) {
      if (minutes == null) return ScheduleReply(CalendarCorrections.notReminding(o.title))
      val id =
        dao.insert(TypeRuleEntity(calendarId = o.calendarId, scope = TypeRuleEntity.SERIES, key = o.eventUid, remindBefore = minutes, title = o.title, createdAt = moment()))
      undo = { dao.find(id)?.let { dao.update(it.copy(removedAt = moment(), changedAt = "")) } }
    } else {
      val wasLive = previous.live
      val type = previous.type.takeIf { wasLive }
      val hidden = wasLive && previous.hidden
      val idle = minutes == null && type == null && !hidden
      dao.update(
        previous.copy(
          type = type,
          hidden = hidden,
          remindBefore = minutes,
          title = previous.title ?: o.title,
          removedAt = if (idle) (previous.removedAt ?: moment()) else null,
          changedAt = "",
        )
      )
      undo = { dao.find(previous.id)?.let { now -> dao.update(previous.copy(uid = now.uid, changedAt = "")) } }
    }
    afterChange()
    val text = if (minutes == null) CalendarCorrections.notReminding(o.title) else CalendarCorrections.reminding(o.title, minutes)
    return ScheduleReply(text, undo = {
      undo()
      afterChange()
    })
  }

  companion object {
    /** How far ahead reminders for calendar events are worked out, as on the PC. */
    const val REMINDER_DAYS_AHEAD = 15L
  }
}
