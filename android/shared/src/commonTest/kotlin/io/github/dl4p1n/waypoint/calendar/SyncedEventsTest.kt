package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.MemorySyncIdentity
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.VectorSchema
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The PC's calendar events on a phone that reads no calendar links of its own (the iPhone): they come through sync,
 * kept whole, and become the occurrences every page reads. Done goes back to the PC. All made up; Dec 8 2026 is a
 * Tuesday, and the phone is in Chicago.
 */
class SyncedEventsTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val now = Instant.parse("2026-12-08T16:05:00Z")
  private val local = LocalDateTime(2026, 12, 8, 10, 5, 0)
  private val zone = TimeZone.of("America/Chicago")
  private val school = "5c000000-0000-4000-8000-000000000001"

  private fun stamp(counter: Int, minute: Int = 0) = "${now.toEpochMilliseconds() - 3_600_000 + minute * 60_000}-${counter.toString().padStart(4, '0')}-3f2a9c1b"

  private fun json(vararg values: Pair<String, Any?>) =
    JsonObject(values.associate { (k, v) -> k to when (v) { null -> JsonNull; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) } })

  private fun calendar(uid: String = school, name: String = "Made-up school") =
    stamp(1).let { s ->
      SyncRecord("calendars", uid, s, null, mapOf(
        "name" to SyncGroup(s, null, json("name" to name)), "host" to SyncGroup(s, null, json("host" to "calendar.example.com")),
        "usually" to SyncGroup(s, null, json("usually" to null)), "travel" to SyncGroup(s, null, json("travel_minutes" to 0)),
        "reminders" to SyncGroup(s, null, json("reminders" to true)), "leave" to SyncGroup(s, null, json("leave_alerts" to false)),
        "position" to SyncGroup(s, null, json("position" to 0)), "made" to SyncGroup(s, null, json("added_at" to "2026-11-01T09:00:00")),
        "removed" to SyncGroup(s, null, json("removed_at" to null)),
      ))
    }

  private fun event(
    n: Int, title: String, date: String, at: String? = null, ends: String? = null, endDate: String? = null, type: String = "Deadline", done: Boolean = false,
    canceled: Boolean = false, hidden: Boolean = false, override: String? = null, overrideAt: String? = null, calendar: String? = school, course: String? = null, s: String = stamp(n), eventUid: String = "made-up-$n",
  ) =
    SyncRecord("calendar_events", uid(n), stamp(n), null, mapOf(
      "feed" to SyncGroup(s, null, json("title" to title, "course" to course, "due_date" to date, "due_at" to at, "calendar" to calendar, "event_uid" to eventUid, "occurrence" to "", "ends_at" to ends, "end_date" to endDate, "location" to null, "repeats" to false)),
      "type" to SyncGroup(s, null, json("type" to type, "guess" to type, "confidence" to 90, "type_source" to "guess", "hidden" to hidden)),
      "close" to SyncGroup(s, null, json("done" to done, "done_at" to null, "canceled" to canceled, "reopened" to false)),
      "override" to SyncGroup(s, null, json("due_override" to override, "due_override_at" to overrideAt)),
    ))

  private fun uid(n: Int) = "ca000000-0000-4000-8000-${n.toString().padStart(12, '0')}"

  private class Parts(val db: WaypointDatabase, val sync: RoomSyncStore, val events: SyncedEvents, val week: WeekStore, val corrections: SeriesCorrections)

  private fun withPhone(on: Boolean = true, block: suspend Parts.() -> Unit) = SyncDbTesting.withDatabase { db ->
    val sync = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { zone })
    if (on) sync.turnOn(now)
    val corrections = SeriesCorrections(db, SharedFiles.rules, { local })
    val events = SyncedEvents(db, corrections, { now }, { zone })
    Parts(db, sync, events, WeekStore(db, SharedFiles.rules, { local }, { zone }, events::sendDone), corrections).block()
  }

  private var seq = 0L

  private suspend fun Parts.arrive(vararg records: SyncRecord) {
    sync.stage(pc, records.toList())
    assertNull(sync.mergeStaged(pc, SyncCursor("pc-epoch", ++seq), now).refused)
    events.refresh()
  }

  private suspend fun Parts.shown() = week.observeOccurrences(LocalDate(2026, 11, 1), LocalDate(2027, 1, 31)).first()

  @Test
  fun the_pcs_events_are_the_occurrences_the_pages_read() = withPhone {
    arrive(
      calendar(),
      event(1, "Paper 2", "2026-12-10", at = "2026-12-10T23:59:00.0000000-06:00", course = "CS 220"),
      event(2, "Made-up fair", "2026-12-08", endDate = "2026-12-11", type = "Event"),
      event(3, "Office hours", "2026-12-08", at = "2026-12-08T14:00:00-06:00", ends = "2026-12-08T15:00:00-06:00", type = "Appointment"),
      event(4, "Canceled thing", "2026-12-08", canceled = true),
      event(5, "Hidden thing", "2026-12-08", hidden = true),
      event(6, "An old feed's", "2026-12-08", calendar = null),
      event(7, "Moved essay", "2026-12-08", at = "2026-12-08T12:00:00-06:00", ends = "2026-12-08T13:00:00-06:00", override = "2026-12-12"),
      event(8, "Handed in", "2026-12-09", done = true),
    )
    val byTitle = shown().associateBy { it.title }
    // One hidden by a rule this phone doesn't have (yet) shows, as each phone works Hide out from the synced rules.
    assertEquals(setOf("Paper 2", "Made-up fair", "Office hours", "Hidden thing", "Moved essay", "Handed in"), byTitle.keys)
    val paper = byTitle.getValue("Paper 2")
    assertEquals(listOf<Any?>(LocalDate(2026, 12, 10), Instant.parse("2026-12-11T05:59:00Z"), "CS 220", EventType.Deadline), listOf(paper.date, paper.start, paper.group, paper.type))
    assertEquals(listOf<Any?>(true, LocalDate(2026, 12, 10)), byTitle.getValue("Made-up fair").let { listOf(it.allDay, it.lastDay) })
    assertEquals(Instant.parse("2026-12-08T21:00:00Z"), byTitle.getValue("Office hours").end)
    assertEquals(listOf<Any?>(true, LocalDate(2026, 12, 12), null), byTitle.getValue("Moved essay").let { listOf(it.allDay, it.date, it.start) }, "A day moved on the PC, with no time")
    assertTrue(byTitle.getValue("Handed in").done)
    assertFalse(events.refresh(), "Nothing new, so nothing is written")
  }

  @Test
  fun an_event_changed_or_gone_on_the_pc_follows_and_keeps_its_place_and_match() = withPhone {
    arrive(calendar(), event(1, "Paper 2", "2026-12-10"), event(2, "Quiz", "2026-12-11"))
    val paper = shown().first { it.title == "Paper 2" }
    db.calendars().setMatch(paper.id, 99)
    arrive(event(1, "Paper 2, part 1", "2026-12-14", s = stamp(1, minute = 5)))
    val moved = shown().first { it.id == paper.id }
    assertEquals(listOf<Any?>("Paper 2, part 1", LocalDate(2026, 12, 14), 99L), listOf(moved.title, moved.date, moved.matchedItemId))
    arrive(SyncRecord("calendar_events", uid(2), stamp(2), stamp(2, minute = 6), emptyMap()))
    assertEquals(listOf("Paper 2, part 1"), shown().map { it.title })
  }

  @Test
  fun an_event_whose_calendar_gave_it_a_new_uid_keeps_its_place_and_match() = withPhone {
    arrive(calendar(), event(1, "Paper 2", "2026-12-10"))
    val paper = shown().single()
    db.calendars().setMatch(paper.id, 99)
    arrive(event(1, "Paper 2", "2026-12-10", s = stamp(1, minute = 5), eventUid = "made-up-new"))
    assertEquals(listOf<Any?>(paper.id, 99L, "made-up-new"), db.calendars().occurrence(paper.id)!!.let { listOf(it.id, it.matchedItemId, it.eventUid) })
    assertEquals(1, shown().size)
  }

  @Test
  fun a_correction_made_here_holds_until_the_pc_has_it() = withPhone {
    arrive(calendar(), event(1, "Study group", "2026-12-10"))
    corrections.correct(shown().single().id, EventType.Appointment)
    events.refresh()
    assertEquals(EventType.Appointment, shown().single().type)
    corrections.correct(shown().single().id, null)
    events.refresh()
    assertEquals(emptyList(), shown())
  }

  @Test
  fun done_here_goes_to_the_pc_and_back_open_again() = withPhone {
    arrive(calendar(), event(1, "Paper 2", "2026-12-10", at = "2026-12-10T23:59:00-06:00"), event(2, "Quiz", "2026-12-11"))
    val before = SyncCursor(sync.epoch(), db.one("SELECT seq FROM sync_clock")!!.toLong())
    val paper = shown().first { it.title == "Paper 2" }
    week.setDone(paper.id, true)
    assertTrue(shown().first { it.id == paper.id }.done)
    events.refresh()
    assertTrue(shown().first { it.id == paper.id }.done, "The kept record has it too")

    val sent = sync.readFeed(pc, before, 10, 1_000_000).records.single()
    assertEquals("calendar_events" to uid(1), sent.table to sent.uid)
    val close = sent.groups.getValue("close")
    assertEquals(json("done" to true, "done_at" to "2026-12-08T10:05:00", "canceled" to false, "reopened" to false), close.value)
    assertEquals(stamp(1), close.base, "Made from the PC's value")
    assertEquals("77d0e1aa", close.stamp.substringAfterLast('-'))
    assertEquals(stamp(1), sent.groups.getValue("feed").stamp, "Only Done changed")

    val again = SyncCursor(sync.epoch(), db.one("SELECT seq FROM sync_clock")!!.toLong())
    week.setDone(paper.id, false)
    events.refresh()
    assertFalse(shown().first { it.id == paper.id }.done)
    val reopened = sync.readFeed(pc, again, 10, 1_000_000).records.single().groups.getValue("close")
    assertEquals(json("done" to false, "done_at" to null, "canceled" to false, "reopened" to false), reopened.value)
    assertEquals(stamp(1), reopened.base, "Still from the PC's value")
    assertTrue(reopened.stamp > close.stamp)
  }

  @Test
  fun a_phone_that_never_paired_keeps_the_events_it_has() = withPhone(on = false) {
    db.exec("INSERT INTO calendars (id, name, host, added_at, uid, changed_at) VALUES (1, 'Made-up college', '', '2026-11-01T09:00:00', 'x', '')")
    db.exec(
      "INSERT INTO calendar_occurrences (calendar_id, event_uid, occurrence, title, all_day, date, type, guess, type_source) VALUES (1, 'e', '', 'Club fair', 1, '2026-12-09', 'Event', 'Event', 'guess')"
    )
    events.refresh()
    assertEquals(listOf("Club fair"), shown().map { it.title })
    week.setDone(shown().single().id, true)
    assertTrue(shown().single().done)
  }
}
