package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.calendar.SyncedEvents
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.sync.engine.MemorySyncIdentity
import io.github.dl4p1n.waypoint.sync.engine.MemoryTextStorage
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.VectorSchema
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Calendar links on the iPhone: adding one reads it and keeps it only when that worked, a later read keeps done marks
 * and takes away what's gone, nothing is fetched with the switch off, and the link itself never reaches the database.
 * Made-up calendar and link; Dec 8 2026 is a Tuesday, and the phone is in Chicago.
 */
class CalendarLinkReaderTest {
  private val start = Instant.parse("2026-12-08T16:05:00Z")
  private var zone = TimeZone.of("America/Chicago")
  private val link = "https://calendar.example.com/made-up/secret-key-1234/basic.ics"

  private fun event(uid: String, title: String, day: String, time: String? = "150000") =
    "BEGIN:VEVENT\r\nUID:$uid\r\nSUMMARY:$title\r\n" + (if (time == null) "DTSTART;VALUE=DATE:$day\r\n" else "DTSTART;TZID=America/Chicago:${day}T$time\r\nDTEND;TZID=America/Chicago:${day}T160000\r\n") + "END:VEVENT\r\n"

  private fun calendar(vararg events: String, name: String? = "Made-up club") =
    "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n" + (name?.let { "X-WR-CALNAME:$it\r\n" } ?: "") + events.joinToString("") + "END:VCALENDAR\r\n"

  /** The made-up web: what the link gives back now, and every address asked for. */
  private class Web(var body: String?) : CalendarHttp {
    val asked = mutableListOf<String>()

    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer {
      asked += url
      return body?.let { HttpAnswer(200, emptyMap(), it.encodeToByteArray()) } ?: HttpAnswer(404, emptyMap(), null)
    }
  }

  private class Parts(val db: WaypointDatabase, val web: Web, val store: MemoryLinkStore, val reader: CalendarLinkReader, val corrections: SeriesCorrections, val clock: Clock)

  private class Clock(var now: Instant)

  private fun withReader(body: String?, readLinks: Boolean = false, block: suspend Parts.() -> Unit) = SyncDbTesting.withDatabase { db ->
    val clock = Clock(start)
    val web = Web(body)
    val store = MemoryLinkStore(readLinks)
    val corrections = SeriesCorrections(db, SharedFiles.rules, { clock.now.toLocalDateTime(zone) })
    val reader = CalendarLinkReader(db, store, CalendarFetcher(web), SharedFiles.rules, SharedFiles.windowsZones, corrections, { clock.now }, { zone })
    Parts(db, web, store, reader, corrections, clock).block()
  }

  private suspend fun Parts.titles(calendarId: Long) = db.calendars().occurrencesOf(calendarId).map { it.title }.sorted()

  @Test
  fun adding_a_link_reads_it_and_keeps_the_link_out_of_the_database() = withReader(calendar(event("a", "Book club", "20261210"), event("b", "Made-up fair", "20261212", time = null))) {
    val reply = reader.addLink("  webcal://calendar.example.com/made-up/secret-key-1234/basic.ics ")
    assertTrue(reply.ok)
    assertEquals("Added Made-up club with 2 events. Waypoint reads it again every hour.", reply.text)
    assertTrue(reader.readLinks, "Adding a link turns reading on")

    val shown = reader.observeCalendars().first().single()
    assertEquals(listOf<Any?>("Made-up club", "calendar.example.com", true, "Read at 10:05 AM. 2 events."), listOf(shown.info.name, shown.info.host, shown.readHere, shown.status))
    assertEquals(listOf("Book club", "Made-up fair"), titles(shown.info.id))
    val club = db.calendars().occurrencesOf(shown.info.id).first { it.title == "Book club" }
    assertEquals(listOf<Any?>("2026-12-10", "2026-12-10T21:00:00Z", false), listOf(club.date, club.startAt, club.allDay))

    // The link is a secret: only the store has it, by the calendar's uid.
    assertEquals(link, store.link(shown.info.uid))
    assertEquals(setOf(shown.info.uid), reader.readHere())
    for (table in listOf("calendars", "calendar_reads", "calendar_occurrences")) {
      val columns = db.one("SELECT group_concat(name, ' || ') FROM pragma_table_info('$table')")!!.split(" || ").joinToString(" || ") { "ifnull(\"$it\", '')" }
      assertEquals("0", db.one("SELECT count(*) FROM $table WHERE ($columns) LIKE '%secret-key%'"), table)
    }
    assertFalse(reply.text.contains("secret-key"))

    assertEquals(CalendarLinks.ALREADY_ADDED, reader.addLink(link).text)
  }

  @Test
  fun a_link_that_does_not_work_is_not_kept() = withReader(null) {
    assertEquals(CalendarLinks.NO_LINK, reader.addLink("  ").text)
    assertEquals(CalendarLinks.NOT_A_LINK, reader.addLink("http://calendar.example.com/a.ics").text)
    assertTrue(web.asked.isEmpty(), "Nothing that isn't an https link is asked for")

    val missing = reader.addLink(link)
    assertFalse(missing.ok)
    assertEquals("Couldn't read that link: the link was not found (404). Check it and try again.", missing.text)
    web.body = "<html>Sign in</html>"
    assertFalse(reader.addLink(link).ok)
    assertTrue(db.calendars().active().isEmpty())
    assertTrue(store.links.isEmpty())
  }

  @Test
  fun a_later_read_keeps_done_marks_takes_away_what_is_gone_and_waits_an_hour() = withReader(calendar(event("a", "Book club", "20261210"), event("b", "Quiz", "20261211"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    val club = db.calendars().occurrencesOf(id).first { it.title == "Book club" }
    db.calendars().setDone(club.id, true, "2026-12-08T10:06:00")

    // Not due yet: nothing is asked for.
    clock.now = start + 30.minutes
    assertEquals(0, reader.refresh())
    assertEquals(1, web.asked.size)

    web.body = calendar(event("a", "Book club (moved)", "20261214"), event("c", "Paper 2", "20261215"))
    clock.now = start + 1.hours
    assertEquals(1, reader.refresh())
    assertEquals(listOf("Book club (moved)", "Paper 2"), titles(id))
    val moved = db.calendars().occurrencesOf(id).first { it.eventUid == "a" }
    assertEquals(listOf<Any?>(club.id, true, "2026-12-14"), listOf(moved.id, moved.done, moved.date))
    assertEquals("Read at 11:05 AM. 2 events.", reader.observeCalendars().first().single().status)

    // A failed read keeps what the last one left and says why, without the link.
    web.body = null
    clock.now = start + 2.hours
    assertEquals(1, reader.refresh())
    assertEquals(listOf("Book club (moved)", "Paper 2"), titles(id))
    val status = reader.observeCalendars().first().single().status
    assertEquals("Couldn't read it at 12:05 PM: the link was not found (404). Waypoint keeps what it had and tries again at 1:05 PM.", status)

    // Refresh now reads it whether it's due or not.
    web.body = calendar(event("c", "Paper 2", "20261215"))
    assertEquals(1, reader.refresh(force = true, only = id))
    assertEquals(listOf("Paper 2"), titles(id))
  }

  @Test
  fun one_empty_read_keeps_the_events_and_a_second_in_a_row_clears_them() = withReader(calendar(event("a", "Book club", "20261210"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    val club = db.calendars().occurrencesOf(id).single()
    db.calendars().setDone(club.id, true, "2026-12-08T10:06:00")
    val full = web.body

    web.body = calendar()
    reader.refresh(force = true)
    assertEquals(listOf<Any?>(club.id, true), db.calendars().occurrencesOf(id).single().let { listOf(it.id, it.done) })
    assertEquals("Read at 10:05 AM. 0 events. It was empty this time, so Waypoint keeps what it had until it's read again.", reader.observeCalendars().first().single().status)

    // Back again: nothing was lost, and the next empty read is a first one.
    web.body = full
    reader.refresh(force = true)
    assertEquals(true, db.calendars().occurrencesOf(id).single().done)
    assertEquals("Read at 10:05 AM. 1 event.", reader.observeCalendars().first().single().status)
    web.body = calendar()
    reader.refresh(force = true)
    assertEquals(1, db.calendars().occurrencesOf(id).size)

    // The same empty body the second time, so it mustn't count as unchanged.
    reader.refresh(force = true)
    assertTrue(db.calendars().occurrencesOf(id).isEmpty())
    assertEquals("Read at 10:05 AM. 0 events.", reader.observeCalendars().first().single().status)
  }

  @Test
  fun new_ids_for_the_same_events_keep_their_check_offs_and_what_was_said_about_them() = withReader(calendar(event("a", "Book club", "20261210"), event("b", "Quiz", "20261211"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    val before = db.calendars().occurrencesOf(id).associateBy { it.title }
    db.calendars().setDone(before.getValue("Quiz").id, true, "2026-12-08T10:06:00")
    corrections.correct(before.getValue("Book club").id, EventType.Appointment)

    web.body = calendar(event("a2", "Book club", "20261210"), event("b2", "Quiz", "20261211"))
    reader.refresh(force = true)
    val after = db.calendars().occurrencesOf(id).associateBy { it.title }
    assertEquals(before.mapValues { it.value.id }, after.mapValues { it.value.id })
    assertEquals("b2" to true, after.getValue("Quiz").let { it.eventUid to it.done })
    assertEquals("Appointment" to "user", after.getValue("Book club").let { it.type to it.typeSource })
    assertEquals(listOf("a2"), db.typeRules().liveFor(id).map { it.key }, "The rule moved, so they don't pile up")
  }

  @Test
  fun check_offs_are_not_carried_when_it_is_not_clear_which_event_is_which() = withReader(calendar(event("a", "Shift", "20261210"), event("b", "Shift", "20261210"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    db.calendars().setDone(db.calendars().occurrencesOf(id).first { it.eventUid == "a" }.id, true, "2026-12-08T10:06:00")
    web.body = calendar(event("c", "Shift", "20261210"), event("d", "Shift", "20261210"))
    reader.refresh(force = true)
    assertEquals(listOf("c" to false, "d" to false), db.calendars().occurrencesOf(id).map { it.eventUid to it.done }.sortedBy { it.first })
  }

  @Test
  fun a_series_split_by_google_stays_hidden() = withReader(calendar(event("club@google.com", "Book club", "20261210"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    corrections.correct(db.calendars().occurrencesOf(id).single().id, null)
    web.body = calendar(event("club@google.com", "Book club", "20261210"), event("club_R20261217T210000@google.com", "Book club, new room", "20261217"))
    reader.refresh(force = true)
    assertEquals(listOf(true, true), db.calendars().occurrencesOf(id).map { it.hidden })
  }

  @Test
  fun untitled_events_are_kept_and_an_unknown_time_zone_is_said() =
    withReader(calendar("BEGIN:VEVENT\r\nUID:u\r\nDTSTART;TZID=Made-up Time:20261210T150000\r\nEND:VEVENT\r\n")) {
      reader.addLink(link)
      assertEquals(listOf("(No title)"), titles(db.calendars().active().single().id))
      val note = "Some times may be off: the calendar uses a time zone Waypoint doesn't know (Made-up Time)."
      assertEquals("Read at 10:05 AM. 1 event. $note", reader.observeCalendars().first().single().status)

      // An unchanged calendar keeps saying it, and one that's put right stops.
      clock.now = start + 1.hours
      reader.refresh()
      assertEquals("Read at 11:05 AM. 1 event. $note", reader.observeCalendars().first().single().status)
      web.body = calendar(event("u", "Book club", "20261210"))
      reader.refresh(force = true)
      assertEquals("Read at 11:05 AM. 1 event.", reader.observeCalendars().first().single().status)
    }

  @Test
  fun a_calendar_that_never_changes_is_still_worked_out_again_each_day() =
    withReader(calendar("BEGIN:VEVENT\r\nUID:w\r\nSUMMARY:Made-up practice\r\nDTSTART;TZID=America/Chicago:20261210T150000\r\nDTEND;TZID=America/Chicago:20261210T160000\r\nRRULE:FREQ=WEEKLY\r\nEND:VEVENT\r\n")) {
      reader.addLink(link)
      val id = db.calendars().active().single().id
      val first = db.calendars().occurrencesOf(id).maxOf { it.date }

      // Later the same day the calendar is as it was, and nothing is worked out again.
      clock.now = start + 1.hours
      assertEquals(1, reader.refresh())
      assertEquals(first, db.calendars().occurrencesOf(id).maxOf { it.date })

      // Half a year on the link still gives the very same calendar: its repeats must reach on from the new day.
      clock.now = start + 181.days
      assertEquals(1, reader.refresh())
      val dates = db.calendars().occurrencesOf(id).map { it.date }
      assertTrue(dates.any { it > "2027-06-07" }, "The weekly event goes on past the day it's read: ${dates.max()}")
      assertTrue(dates.max() > first)
      assertEquals(null, db.calendars().read(id)!!.lastError)
    }

  @Test
  fun a_calendar_that_never_changes_is_worked_out_again_in_a_new_time_zone() =
    withReader(calendar("BEGIN:VEVENT\r\nUID:f\r\nSUMMARY:Made-up walk\r\nDTSTART:20261210T150000\r\nDTEND:20261210T160000\r\nEND:VEVENT\r\n")) {
      reader.addLink(link)
      val id = db.calendars().active().single().id
      assertEquals("2026-12-10T21:00:00Z", db.calendars().occurrencesOf(id).single().startAt)

      // An event with no zone of its own is at 3 PM wherever the phone is.
      zone = TimeZone.of("America/Denver")
      clock.now = start + 1.hours
      assertEquals(1, reader.refresh())
      assertEquals("2026-12-10T22:00:00Z", db.calendars().occurrencesOf(id).single().startAt)
    }

  @Test
  fun a_read_cut_off_at_its_limit_keeps_the_done_marks_of_the_events_it_left_out() {
    // 24 made-up things every day: more than the 5,000 a read keeps, so the furthest ones are left out.
    val daily = (1..24).joinToString("") { n ->
      val uid = "d" + n.toString().padStart(2, '0')
      "BEGIN:VEVENT\r\nUID:$uid\r\nSUMMARY:Made-up round $n\r\nDTSTART;TZID=America/Chicago:20261101T150000\r\nDTEND;TZID=America/Chicago:20261101T160000\r\nRRULE:FREQ=DAILY\r\nEND:VEVENT\r\n"
    }
    withReader(calendar(daily)) {
      reader.addLink(link)
      val id = db.calendars().active().single().id
      val all = db.calendars().occurrencesOf(id)
      assertEquals(5000, all.size)
      val last = all.sortedWith(compareBy({ it.startAt }, { it.eventUid })).last()
      db.calendars().setDone(last.id, true, "2026-12-08T10:06:00")

      // One more event, sooner than the rest, pushes the last one past the limit: the read no longer gives it.
      web.body = calendar(event("x", "Made-up extra", "20261209") + daily)
      clock.now = start + 1.hours
      assertEquals(1, reader.refresh())
      assertTrue(db.calendars().occurrencesOf(id).any { it.eventUid == "x" })
      assertEquals(true, db.calendars().occurrencesOf(id).firstOrNull { it.id == last.id }?.done, "Left out of the read, not gone from the calendar")

      // The extra one goes again, and the event that was left out is still there and still checked off.
      web.body = calendar(daily)
      clock.now = start + 2.hours
      assertEquals(1, reader.refresh())
      val after = db.calendars().occurrencesOf(id)
      assertFalse(after.any { it.eventUid == "x" })
      assertEquals(true, after.firstOrNull { it.eventUid == last.eventUid && it.occurrence == last.occurrence }?.done)
    }
  }

  @Test
  fun nothing_is_fetched_with_the_switch_off_or_for_a_calendar_with_no_link_here() = withReader(calendar(event("a", "Book club", "20261210"))) {
    reader.addLink(link)
    val asked = web.asked.size
    // One the PC added: this phone has no link for it.
    val pcs = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "school.example.org", position = 1, addedAt = "2026-11-01T09:00:00", uid = "5c000000-0000-4000-8000-000000000001"))
    clock.now = start + 3.hours
    reader.readLinks = false
    assertEquals(0, reader.refresh(force = true))
    assertEquals(asked, web.asked.size)

    reader.readLinks = true
    assertEquals(1, reader.refresh(force = true))
    assertEquals(listOf(link), web.asked.drop(asked))
    val rows = reader.observeCalendars().first()
    assertEquals(listOf(true, false), rows.map { it.readHere })
    assertEquals(CalendarLinks.FROM_PC, rows.first { it.info.id == pcs }.status)
  }

  @Test
  fun options_are_saved_and_a_new_usually_types_the_events_again() = withReader(calendar(event("a", "Made-up thing", "20261210"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    assertEquals(CalendarLinks.NO_NAME, reader.saveOptions(id, " ", null, "", true, false).text)
    assertEquals(CalendarCorrections.TRAVEL_PROBLEM, reader.saveOptions(id, "Club", null, "999", true, false).text)

    val reply = reader.saveOptions(id, " Club nights ", EventType.Appointment, "15", reminders = false, leaveAlerts = true)
    assertEquals(CalendarCorrections.saved("Club nights"), reply.text)
    val row = db.calendars().find(id)!!
    assertEquals(listOf<Any?>("Club nights", "Appointment", 15, false, true), listOf(row.name, row.usually, row.travelMinutes, row.reminders, row.leaveAlerts))
    assertEquals(2, web.asked.size, "A new Usually reads the calendar again")
    assertEquals("Appointment", db.calendars().occurrencesOf(id).single().type)
  }

  @Test
  fun deleting_a_calendar_can_be_undone_and_its_link_goes_at_the_next_start() = withReader(calendar(event("a", "Book club", "20261210"))) {
    reader.addLink(link)
    val row = db.calendars().active().single()
    val reply = reader.deleteCalendar(row.id)
    assertEquals("Deleted Made-up club and its events.", reply.text)
    assertTrue(reader.observeCalendars().first().isEmpty())
    assertNotNull(reply.undo).invoke()
    assertEquals(listOf(true), reader.observeCalendars().first().map { it.readHere })

    reader.deleteCalendar(row.id)
    reader.forgetDeleted()
    assertNull(store.link(row.uid))
    clock.now = start + 5.hours
    assertEquals(0, reader.refresh(force = true))
  }

  @Test
  fun a_typed_item_follows_its_event_to_a_new_day_and_undo_keeps_it_where_it_was() = withReader(calendar(event("a", "Paper 2", "20261210"))) {
    reader.addLink(link)
    val id = db.calendars().active().single().id
    val item = db.items().insert(ItemEntity(kind = "Deadline", title = "Paper 2", dueDate = "2026-12-10"))
    db.calendars().setMatch(db.calendars().occurrencesOf(id).single().id, item)

    web.body = calendar(event("a", "Paper 2", "20261214"))
    clock.now = start + 1.hours
    reader.refresh()
    assertEquals("2026-12-14", db.items().find(item)!!.dueDate)
    val follows = listOf(FollowedItem(item, "Paper 2", LocalDate(2026, 12, 10), LocalDate(2026, 12, 14), "Made-up club"))
    assertEquals("Moved Paper 2 to Monday, as Made-up club says.", CalendarFollow.message(follows, LocalDate(2026, 12, 8)))

    reader.keepDates(follows)
    assertEquals("2026-12-10", db.items().find(item)!!.dueDate)
    web.body = calendar(event("a", "Paper 2", "20261216"))
    clock.now = start + 2.hours
    reader.refresh()
    assertEquals("2026-12-10", db.items().find(item)!!.dueDate, "After Undo the item keeps its own date")
  }

  @Test
  fun the_pcs_events_coming_in_leave_this_phones_own_calendar_alone() = SyncDbTesting.withDatabase { db ->
    val sync = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity("77d0e1aa2b3c4d5e8f60718293a4b5c6"), zone = { zone })
    sync.turnOn(start)
    val store = MemoryLinkStore(false)
    val corrections = SeriesCorrections(db, SharedFiles.rules, { start.toLocalDateTime(zone) })
    val web = Web(calendar(event("a", "Book club", "20261210")))
    val reader = CalendarLinkReader(db, store, CalendarFetcher(web), SharedFiles.rules, SharedFiles.windowsZones, corrections, { start }, { zone })
    reader.addLink(link)
    val own = db.calendars().active().single()
    // Left from a calendar the PC read, whose events are no longer kept: those go, as before.
    val pcs = db.calendars().insert(CalendarEntity(name = "Made-up school", host = "school.example.org", position = 1, addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(listOf(db.calendars().occurrencesOf(own.id).single().copy(id = 0, calendarId = pcs, title = "Old quiz")))

    val events = SyncedEvents(db, corrections, { start }, { zone }, readHere = reader::readHere)
    assertTrue(events.refresh())
    assertEquals(listOf("Book club"), db.calendars().occurrencesOf(own.id).map { it.title })
    assertTrue(db.calendars().occurrencesOf(pcs).isEmpty())
  }

  @Test
  fun the_links_file_keeps_the_switch_and_the_links_and_a_broken_one_reads_as_off() {
    val file = MemoryTextStorage()
    val first = FileLinkStore(file)
    assertFalse(first.readLinks)
    assertNull(file.read(), "Nothing is written until something changes")
    first.readLinks = true
    first.save("uid-1", link)
    first.save("uid-2", "https://calendar.example.org/other.ics")
    first.keepNote("uid-1", "Some times may be off.")
    first.keepNote("uid-2", "Some times may be off.")
    first.forget("uid-2")

    val again = FileLinkStore(file)
    assertTrue(again.readLinks)
    assertEquals(link, again.link("uid-1"))
    assertEquals(setOf("uid-1"), again.uids())
    assertEquals("Some times may be off." to null, again.note("uid-1") to again.note("uid-2"))
    again.keepNote("uid-1", null)
    assertNull(FileLinkStore(file).note("uid-1"))

    val broken = FileLinkStore(MemoryTextStorage("not json"))
    assertFalse(broken.readLinks)
    assertTrue(broken.uids().isEmpty())

    // There but not readable yet (before the first unlock): nothing is fetched, nothing is written over it, and it's
    // read once it can be.
    val locked = LockedStorage(file.read()!!)
    val early = FileLinkStore(locked)
    assertFalse(early.readLinks)
    early.save("uid-3", "https://calendar.example.org/third.ics")
    early.readLinks = false
    assertEquals(0, locked.writes)
    locked.readable = true
    assertTrue(early.readLinks)
    assertEquals(setOf("uid-1"), early.uids())
  }

  private class LockedStorage(private val text: String) : io.github.dl4p1n.waypoint.sync.engine.TextStorage {
    var readable = false
    var writes = 0
    override val exists = true

    override fun read(): String? = text.takeIf { readable }

    override fun write(text: String) {
      writes++
    }
  }
}
