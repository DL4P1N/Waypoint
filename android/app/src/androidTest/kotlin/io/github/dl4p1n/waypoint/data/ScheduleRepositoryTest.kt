package io.github.dl4p1n.waypoint.data

import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toJavaInstant
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarHttp
import io.github.dl4p1n.waypoint.core.calendar.CalendarLinks
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.data.calendar.MemoryLinkStore
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import io.github.dl4p1n.waypoint.core.calendar.CalendarFollow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The regular schedule and calendar links on a real database: adding a link with a fake web, reading it again, done
 * marks that stay, the switch that stops every fetch, and Delete with Undo. Every link and event is made up.
 */
@RunWith(AndroidJUnit4::class)
class ScheduleRepositoryTest {
  @get:Rule val migrations = MigrationTesting.helper()

  private val zone = ZoneId.of("America/Chicago")
  private var now = Instant.parse("2026-12-09T16:00:00Z")
  private lateinit var db: WaypointDatabase
  private lateinit var links: MemoryLinkStore
  private lateinit var repo: ScheduleRepository
  private val requests = mutableListOf<String>()
  private var body = calendar("Dentist")

  private fun calendar(title: String, extra: String = "") =
    listOf(
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "X-WR-CALNAME:Made-up family",
        "BEGIN:VEVENT",
        "UID:dentist-1",
        "DTSTART:20261210T210000Z",
        "DTEND:20261210T220000Z",
        "SUMMARY:$title",
        "LOCATION:412 Oak Ave",
        "END:VEVENT",
        extra,
        "END:VCALENDAR",
      )
      .filter { it.isNotEmpty() }
      .joinToString("\r\n", postfix = "\r\n")

  private val shift =
    listOf("BEGIN:VEVENT", "UID:shift-1", "DTSTART:20261212T120000Z", "DTEND:20261212T200000Z", "SUMMARY:Closing shift", "END:VEVENT").joinToString("\r\n")

  @Before
  fun open() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = WaypointDatabase.inMemory(context)
    links = MemoryLinkStore(readLinks = false)
    val http = CalendarHttp { url, _, _ ->
      requests += url
      HttpAnswer(200, emptyMap(), body.toByteArray())
    }
    repo =
      ScheduleRepository(
        db,
        links,
        CalendarFetcher(http) { now },
        rules = { SharedCalendarFiles.rules(context.assets) },
        zones = { SharedCalendarFiles.windowsZones(context.assets) },
        clock = { now },
        zone = { zone },
      )
  }

  @After fun close() = db.close()

  private fun occurrences() = runBlocking { repo.observeOccurrences(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)).first() }

  @Test
  fun a_link_is_read_once_when_added_and_named_from_the_calendar() = runBlocking {
    val reply = repo.addLink("webcal://calendar.example.com/made-up.ics")
    assertTrue(reply.text, reply.ok)
    assertEquals("Added Made-up family with 1 event. Waypoint reads it again every hour.", reply.text)
    assertEquals(listOf("https://calendar.example.com/made-up.ics"), requests)
    assertTrue(links.readLinks)

    val calendars = repo.observeCalendars().first()
    assertEquals("Made-up family", calendars.single().info.name)
    assertEquals("calendar.example.com", calendars.single().info.host)
    assertTrue(calendars.single().status.startsWith("Read at 10:00 AM."))
    assertFalse(calendars.single().status.contains("made-up.ics"))
    assertEquals(EventType.Appointment, occurrences().single().type)
    // The link is only in the link store, never in the database.
    assertTrue(MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM calendars").none { row -> row.values.any { it.toString().contains("made-up.ics") } })
  }

  @Test
  fun bad_links_and_twins_are_refused_in_plain_words() = runBlocking {
    assertEquals(CalendarLinks.NO_LINK, repo.addLink("  ").text)
    assertEquals(CalendarLinks.NOT_A_LINK, repo.addLink("http://calendar.example.com/a.ics").text)
    repo.addLink("https://calendar.example.com/made-up.ics")
    assertEquals(CalendarLinks.ALREADY_ADDED, repo.addLink("webcal://calendar.example.com/made-up.ics").text)
    assertEquals(1, requests.size)
  }

  @Test
  fun a_later_read_keeps_done_marks_and_a_shift_is_not_guessed() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    repo.setDone(occurrences().single(), true)

    body = calendar("Dentist checkup", shift)
    now = now.plus(Duration.ofMinutes(61))
    assertEquals(1, repo.refresh())
    val read = occurrences().associateBy { it.eventUid }
    assertTrue(read.getValue("dentist-1").done)
    assertEquals("Dentist checkup", read.getValue("dentist-1").title)
    // A work shift is only a shift when the user says so: the calendar isn't Usually Work shift.
    assertEquals(EventType.Event, read.getValue("shift-1").type)

    // Not due yet: nothing is fetched.
    assertEquals(0, repo.refresh())
    assertEquals(2, requests.size)
  }

  @Test
  fun with_reading_off_nothing_is_ever_fetched() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    repo.readLinks = false
    now = now.plus(Duration.ofHours(5))
    assertEquals(0, repo.refresh(force = true))
    assertEquals(1, requests.size)
  }

  @Test
  fun deleting_a_calendar_hides_its_events_and_undo_brings_them_back() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val id = repo.observeCalendars().first().single().info.id
    val reply = repo.deleteCalendar(id)
    assertEquals("Deleted Made-up family and its events.", reply.text)
    assertTrue(repo.observeCalendars().first().isEmpty())
    assertTrue(occurrences().isEmpty())
    reply.undo!!.invoke()
    assertEquals(1, occurrences().size)
  }

  @Test
  fun the_regular_schedule_saves_changes_and_deletes_with_undo() = runBlocking {
    val draft = ScheduleDraft("CS 101", EventType.Class, setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime.of(9, 0), LocalTime.of(10, 15), "ABC 100", "20")
    assertEquals("Saved. Waypoint uses it straight away.", repo.saveEntry(draft).text)
    assertEquals("Give it a name, like CS 101 or Soccer practice.", repo.saveEntry(draft.copy(name = "")).text)
    val (id, entry) = repo.observeEntries().first().single()
    assertEquals(setOf("MONDAY", "WEDNESDAY"), entry.days.map { it.name }.toSet())
    assertEquals(20, entry.travelMinutes)

    repo.saveEntry(draft.copy(place = "ABC 200"), id)
    assertEquals("ABC 200", repo.entry(id)!!.place)
    val row = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT days, start_time, uid FROM regular_schedule").single()
    assertEquals("Monday,Wednesday", row["days"])
    assertEquals("09:00", row["start_time"])
    assertTrue((row["uid"] as String).isNotEmpty())

    val deleted = repo.deleteEntry(id)
    assertEquals("Deleted CS 101", deleted.text)
    assertTrue(repo.observeEntries().first().isEmpty())
    deleted.undo!!.invoke()
    assertEquals(1, repo.observeEntries().first().size)
  }

  @Test
  fun commitments_join_the_schedule_and_calendar_appointments() = runBlocking {
    repo.saveEntry(ScheduleDraft("CS 101", EventType.Class, setOf(DayOfWeek.THURSDAY), LocalTime.of(9, 0), LocalTime.of(10, 15), "ABC 100", "20"))
    repo.addLink("https://calendar.example.com/made-up.ics")
    val commitments = repo.commitmentsNow()
    // Thursday Dec 10: CS 101 at 9, the dentist at 3 PM.
    assertEquals(listOf("CS 101", "Dentist"), commitments.on(LocalDate.of(2026, 12, 10).toKotlinLocalDate()).map { it.title })
    assertNull(commitments.on(LocalDate.of(2026, 12, 11).toKotlinLocalDate()).firstOrNull())
  }

  @Test
  fun bedtime_reads_nothing_until_there_is_a_schedule_then_the_first_class_of_a_morning() = runBlocking {
    assertNull(repo.commitments(zone))
    repo.saveEntry(ScheduleDraft("CS 101", EventType.Class, setOf(DayOfWeek.THURSDAY), LocalTime.of(9, 0), LocalTime.of(10, 15), "ABC 100", "20"))
    val first = repo.commitments(zone)!!.firstOn(LocalDate.of(2026, 12, 10).toKotlinLocalDate(), planNightOnly = true)!!
    assertEquals("CS 101", first.title)
    assertEquals(LocalTime.of(9, 0), first.start.toJavaInstant().atZone(zone).toLocalTime())
  }

  @Test
  fun a_calendar_thats_too_big_is_a_failed_read_that_keeps_what_there_was() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val before = occurrences()
    assertEquals(1, before.size)

    body = calendar("Dentist", "BEGIN:VEVENT\r\nEND:VEVENT\r\n".repeat(50_000).trim())
    now = now.plus(Duration.ofMinutes(61))
    assertEquals(1, repo.refresh())
    assertEquals(before, occurrences())
    val status = repo.observeCalendars().first().single().status
    assertTrue(status, "it has more in it than Waypoint can read" in status)
    assertFalse(repo.addLink("https://calendar.example.com/other.ics").ok)
    assertEquals(1, repo.observeCalendars().first().size)

    // Once the calendar is put right it's read again.
    body = calendar("Haircut")
    repo.refresh(force = true)
    assertEquals("Haircut", occurrences().single().title)
  }

  private fun itemDate(id: Long) = runBlocking { db.items().find(id)!!.dueDate }

  @Test
  fun a_typed_item_follows_its_event_to_a_new_date_and_undo_keeps_it_there() = runBlocking {
    val id = db.items().insert(ItemEntity(kind = "Event", title = "Dentist", dueDate = "2026-12-10", dueTime = "15:00"))
    repo.addLink("https://calendar.example.com/made-up.ics")
    assertEquals(id, occurrences().single().matchedItemId)

    // The calendar moves the dentist a day on: the typed item follows, and the bar hears of it.
    val heard = async(start = CoroutineStart.UNDISPATCHED) { repo.follows.first() }
    body = calendar("Dentist").replace("20261210T21", "20261211T21").replace("20261210T22", "20261211T22")
    now = now.plus(Duration.ofMinutes(61))
    repo.refresh()
    val follows = heard.await()
    assertEquals("2026-12-11", itemDate(id))
    assertEquals("Moved Dentist to Friday, as Made-up family says.", CalendarFollow.message(follows, LocalDate.of(2026, 12, 9)))

    // Undo puts it back, and the next move leaves it there.
    repo.keepDates(follows)
    assertEquals("2026-12-10", itemDate(id))
    body = calendar("Dentist").replace("20261210T21", "20261212T21").replace("20261210T22", "20261212T22")
    now = now.plus(Duration.ofMinutes(61))
    repo.refresh()
    assertEquals("2026-12-10", itemDate(id))
  }

  @Test
  fun the_quiet_line_shows_only_for_a_read_calendar_with_nothing_in_the_next_7_days() = runBlocking {
    val today = LocalDate.of(2026, 12, 9)
    assertFalse(repo.observeQuietWeek(today).first())
    repo.addLink("https://calendar.example.com/made-up.ics")
    // The dentist is tomorrow.
    assertFalse(repo.observeQuietWeek(today).first())
    assertTrue(repo.observeQuietWeek(today.plusDays(2)).first())
  }
}
