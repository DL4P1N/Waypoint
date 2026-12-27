package io.github.dl4p1n.waypoint.data

import kotlinx.datetime.toKotlinLocalDate
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarHttp
import io.github.dl4p1n.waypoint.core.calendar.CalendarReminders
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import io.github.dl4p1n.waypoint.core.calendar.SharedCalendarFiles
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.TypeSource
import io.github.dl4p1n.waypoint.data.calendar.MemoryLinkStore
import io.github.dl4p1n.waypoint.data.calendar.ScheduleRepository
import io.github.dl4p1n.waypoint.calendar.toInfo
import io.github.dl4p1n.waypoint.calendar.toStored
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Corrections that stick across reads, Hide this series and Show again, typed items matched to calendar events and
 * Not the same, a calendar's own options, rules that arrive by sync, and reminders by type, on a real database with a
 * fake web. Every event is made up. Wednesday Dec 9 2026, 10:00 AM in Chicago.
 */
@RunWith(AndroidJUnit4::class)
class CalendarCorrectionsRepositoryTest {
  private val zone = ZoneId.of("America/Chicago")
  private var now = Instant.parse("2026-12-09T16:00:00Z")
  private lateinit var db: WaypointDatabase
  private lateinit var repo: ScheduleRepository
  private val requests = mutableListOf<String>()
  private val itemsDone = mutableListOf<Pair<Long, Boolean>>()

  private fun event(uid: String, title: String, start: String, end: String, extra: String = "") =
    listOf("BEGIN:VEVENT", "UID:$uid", "DTSTART:$start", "DTEND:$end", "SUMMARY:$title", extra, "END:VEVENT").filter { it.isNotEmpty() }

  private val body =
    (listOf("BEGIN:VCALENDAR", "VERSION:2.0", "X-WR-CALNAME:Made-up family") +
        event("q1", "Quiz 1 [MADE 101]", "20261211T150000Z", "20261211T153000Z") +
        event("q2", "Quiz 2 [MADE 101]", "20261218T150000Z", "20261218T153000Z") +
        event("trash", "Trash pickup", "20261210T130000Z", "20261210T131500Z", "RRULE:FREQ=WEEKLY;COUNT=4") +
        event("exam", "MADE 101 Midterm exam", "20261214T160000Z", "20261214T170000Z") +
        listOf("BEGIN:VEVENT", "UID:paper", "DTSTART;VALUE=DATE:20261211", "DTEND;VALUE=DATE:20261212", "SUMMARY:Paper 2 [MADE 101]", "END:VEVENT", "END:VCALENDAR"))
      .joinToString("\r\n", postfix = "\r\n")

  @Before
  fun open() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    db = WaypointDatabase.inMemory(context)
    val http = CalendarHttp { url, _, _ ->
      requests += url
      HttpAnswer(200, emptyMap(), body.toByteArray())
    }
    repo =
      ScheduleRepository(
        db,
        MemoryLinkStore(readLinks = false),
        CalendarFetcher(http) { now },
        rules = { SharedCalendarFiles.rules(context.assets) },
        zones = { SharedCalendarFiles.windowsZones(context.assets) },
        clock = { now },
        zone = { zone },
        itemDone = { id, done -> itemsDone += id to done },
      )
  }

  @After fun close() = db.close()

  private fun all(): Map<String, StoredOccurrence> = runBlocking {
    db.calendars().occurrencesOf(calendarId()).map { it.toStored() }.associateBy { it.eventUid }
  }

  private fun shown() = runBlocking { repo.observeOccurrences(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 31)).first() }

  private fun calendarId() = runBlocking { db.calendars().active().single().id }

  private fun sql(text: String) = db.openHelper.writableDatabase.execSQL(text)

  @Test
  fun a_corrected_type_sticks_across_reads_and_also_for_like_it_takes_the_rest() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val q1 = all().getValue("q1")
    val reply = repo.correct(q1.id, EventType.Class)
    assertEquals("Every 'Quiz 1' is a class now.", reply.text)
    assertEquals("Also for 1 like it", reply.also!!.label)
    assertEquals(EventType.Class to TypeSource.User, all().getValue("q1").let { it.type to it.typeSource })
    assertEquals(100, all().getValue("q1").confidence)
    val q2Before = all().getValue("q2").type

    // Read again from scratch: the correction is used on the read.
    repo.readAgain(calendarId())
    assertEquals(EventType.Class, all().getValue("q1").type)
    assertEquals(TypeSource.User, all().getValue("q1").typeSource)

    val more = reply.also!!.run()
    assertEquals("1 more like it is a class now.", more.text)
    assertEquals(EventType.Class to TypeSource.Title, all().getValue("q2").let { it.type to it.typeSource })
    repo.readAgain(calendarId())
    assertEquals(EventType.Class, all().getValue("q2").type)

    // Undo takes back the title rule and the rows.
    more.undo!!.invoke()
    assertEquals(q2Before, all().getValue("q2").type)
    assertEquals(1, MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM calendar_type_rules WHERE scope = 'title' AND removed_at IS NOT NULL").size)
    reply.undo!!.invoke()
    repo.readAgain(calendarId())
    assertEquals(TypeSource.Guess, all().getValue("q1").typeSource)
    val rule = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM calendar_type_rules WHERE scope = 'series'").single()
    assertEquals("q1", rule["key"])
    assertEquals("Quiz 1", rule["title"])
    assertNotNull(rule["removed_at"])
    assertTrue(rule["uid"]!!.isNotEmpty())
  }

  @Test
  fun hide_this_series_hides_it_on_every_read_and_show_again_brings_it_back() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val trash = all().getValue("trash")
    assertEquals("Hid every 'Trash pickup'.", repo.correct(trash.id, null).text)
    assertTrue(shown().none { it.eventUid == "trash" })
    repo.readAgain(calendarId())
    assertTrue(shown().none { it.eventUid == "trash" })
    assertTrue(all().getValue("trash").hidden)
    assertTrue(repo.commitmentsNow().on(LocalDate.of(2026, 12, 10).toKotlinLocalDate()).none { it.title == "Trash pickup" })

    val hidden = repo.observeHidden().first().single()
    assertEquals("Trash pickup · Made-up family", hidden.line)
    assertEquals("Trash pickup shows again.", repo.showAgain(hidden.ruleId).text)
    assertTrue(repo.observeHidden().first().isEmpty())
    assertEquals(4, shown().count { it.eventUid == "trash" })
    // A rule left with nothing to do goes.
    assertNotNull(MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT removed_at FROM calendar_type_rules").single()["removed_at"])
  }

  @Test
  fun a_typed_item_and_the_same_event_show_once_until_not_the_same() = runBlocking {
    sql("INSERT INTO items (kind, title, due_date, done, canceled) VALUES ('Deadline', 'Paper 2', '2026-12-11', 0, 0)")
    val itemId = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT id FROM items").single()["id"]!!.toLong()
    repo.addLink("https://calendar.example.com/made-up.ics")
    assertEquals(EventType.Deadline, all().getValue("paper").type)
    assertEquals(itemId, all().getValue("paper").matchedItemId)
    assertEquals(setOf(itemId), repo.observeMatchedItems().first())
    assertTrue(CalendarReminders.plan(all().getValue("paper"), db.calendars().active().single().toInfo(), zone, repo.threshold).isEmpty())

    // Done on the typed item marks the event; Done on the event marks the item.
    sql("UPDATE items SET done = 1 WHERE id = $itemId")
    repo.matchTypedItems()
    assertTrue(all().getValue("paper").done)
    repo.setDone(all().getValue("paper").id, false)
    assertEquals(listOf(itemId to false), itemsDone)

    assertEquals("Paper 2 and the calendar event show on their own now.", repo.notTheSame(itemId, "Paper 2")!!.text)
    assertNull(all().getValue("paper").matchedItemId)
    repo.readAgain(calendarId())
    repo.matchTypedItems()
    assertNull(all().getValue("paper").matchedItemId)
    assertTrue(repo.observeMatchedItems().first().isEmpty())
    assertNull(repo.notTheSame(itemId, "Paper 2"))
  }

  @Test
  fun a_deleted_item_lets_its_event_show_again() = runBlocking {
    sql("INSERT INTO items (kind, title, due_date, done, canceled) VALUES ('Deadline', 'Paper 2', '2026-12-11', 0, 0)")
    repo.addLink("https://calendar.example.com/made-up.ics")
    assertNotNull(all().getValue("paper").matchedItemId)
    sql("DELETE FROM items")
    repo.matchTypedItems()
    assertNull(all().getValue("paper").matchedItemId)
  }

  @Test
  fun a_calendars_options_save_and_a_new_usually_reads_it_again() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val id = calendarId()
    assertEquals("Minutes to get there has to be between 0 and 240.", repo.saveOptions(id, null, "241", true, false).text)
    val reads = requests.size
    assertEquals("Saved. Made-up family uses these straight away.", repo.saveOptions(id, EventType.Exam, "20", false, true).text)
    val info = db.calendars().find(id)!!.toInfo()
    assertEquals(listOf<Any?>(EventType.Exam, 20, false, true), listOf(info.usually, info.travelMinutes, info.reminders, info.leaveAlerts))
    assertEquals(reads + 1, requests.size)
    // Reminders off: none from this calendar.
    assertTrue(repo.remindersNow(zone).isEmpty())
    repo.saveOptions(id, EventType.Exam, "", true, true)
    assertEquals(0, db.calendars().find(id)!!.travelMinutes)
    assertEquals(reads + 1, requests.size)
    assertTrue(repo.remindersNow(zone).any { it.title == "MADE 101 Midterm exam" })
  }

  @Test
  fun rules_from_another_device_apply_at_once_and_read_the_calendar_again() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val id = calendarId()
    sql("INSERT INTO calendar_type_rules (calendar_id, scope, `key`, type, hidden, title, created_at, uid) VALUES ($id, 'series', 'exam', 'Deadline', 0, 'Midterm', '2026-12-09T09:00:00', 'rule-from-pc')")
    val reads = requests.size
    repo.afterSync(listOf("calendar_type_rules/rule-from-pc"))
    assertEquals(EventType.Deadline to TypeSource.User, all().getValue("exam").let { it.type to it.typeSource })
    assertEquals(reads + 1, requests.size)
    assertFalse(all().getValue("exam").hidden)
  }

  @Test
  fun check_these_lists_unsure_series_and_a_pick_takes_it_off() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    sql("UPDATE calendar_occurrences SET type_source = 'guess', confidence = 10 WHERE event_uid = 'trash'")
    sql("UPDATE calendar_occurrences SET type_source = 'guess', confidence = 95 WHERE event_uid <> 'trash'")
    val unsure = repo.observeUnsure().first().single()
    assertEquals("trash", unsure.eventUid)
    assertTrue(unsure.line.startsWith("Trash pickup · Made-up family · maybe "))
    assertEquals("Every 'Trash pickup' is an event now.", repo.correctSeries(unsure.calendarId, unsure.eventUid, EventType.Event).text)
    assertTrue(repo.observeUnsure().first().isEmpty())
  }

  @Test
  fun remind_me_before_saves_the_series_rule_keeps_its_type_and_replaces_the_reminders() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val exam = all().getValue("exam")
    repo.correct(exam.id, EventType.Exam)
    // An exam's own: a day before and 45 minutes before.
    assertEquals(2, repo.remindersNow(zone).count { it.occurrenceId == exam.id })
    assertNull(repo.seriesRemindBefore(exam.id))

    val reply = repo.remindBefore(exam.id, 60)
    assertEquals("Waypoint reminds you 1 hour before every 'MADE 101 Midterm exam'.", reply.text)
    assertEquals(listOf(Instant.parse("2026-12-14T15:00:00Z")), repo.remindersNow(zone).filter { it.occurrenceId == exam.id }.map { it.at })
    assertEquals(60, repo.seriesRemindBefore(exam.id))
    val rule = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM calendar_type_rules WHERE `key` = 'exam'").single()
    assertEquals(listOf<Any?>("Exam", "0", "60", null), listOf(rule["type"], rule["hidden"], rule["remind_before"], rule["removed_at"]))
    assertEquals(EventType.Exam, all().getValue("exam").type)

    assertEquals("Waypoint reminds you the evening before every 'MADE 101 Midterm exam'.", repo.remindBefore(exam.id, -1).text)
    assertEquals(listOf(Instant.parse("2026-12-14T01:00:00Z")), repo.remindersNow(zone).filter { it.occurrenceId == exam.id }.map { it.at })

    // No reminder: back to the exam's own, and the rule keeps its type.
    val none = repo.remindBefore(exam.id, null)
    assertEquals("No reminders for every 'MADE 101 Midterm exam' now.", none.text)
    assertNull(repo.seriesRemindBefore(exam.id))
    assertEquals(2, repo.remindersNow(zone).count { it.occurrenceId == exam.id })
    none.undo!!.invoke()
    assertEquals(-1, repo.seriesRemindBefore(exam.id))
  }

  @Test
  fun remind_me_before_on_a_series_with_no_rule_makes_one_and_undo_takes_it_away() = runBlocking {
    repo.addLink("https://calendar.example.com/made-up.ics")
    val trashRows = db.calendars().occurrencesOf(calendarId()).filter { it.eventUid == "trash" }
    val trash = trashRows.first()
    val trashIds = trashRows.map { it.id }.toSet()
    val before = repo.remindersNow(zone).filter { it.occurrenceId in trashIds }
    val reply = repo.remindBefore(trash.id, 15)
    assertEquals("Waypoint reminds you 15 minutes before every 'Trash pickup'.", reply.text)
    // Every occurrence of the series, whatever its type.
    val planned = repo.remindersNow(zone).filter { it.occurrenceId in trashIds }
    assertTrue(planned.isNotEmpty())
    assertTrue(planned.all { it.text.startsWith("Starts at") && it.key.endsWith("/9-15") })
    reply.undo!!.invoke()
    assertNull(repo.seriesRemindBefore(trash.id))
    assertEquals(before.map { it.key }, repo.remindersNow(zone).filter { it.occurrenceId in trashIds }.map { it.key })
    val rule = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM calendar_type_rules WHERE `key` = 'trash'").single()
    assertNotNull(rule["removed_at"])
  }

  @Test
  fun the_same_event_in_two_calendars_shows_once_from_the_higher_one() = runBlocking {
    repo.addLink("https://calendar.example.com/one.ics")
    repo.addLink("https://calendar.example.com/two.ics")
    val (first, second) = db.calendars().active()
    val firstIds = db.calendars().occurrencesOf(first.id).map { it.id }.toSet()
    val secondIds = db.calendars().occurrencesOf(second.id).map { it.id }.toSet()
    assertEquals(firstIds.size, secondIds.size)

    sql("UPDATE calendar_occurrences SET type = 'Exam' WHERE event_uid = 'exam'")
    val seen = shown()
    assertTrue(seen.isNotEmpty())
    assertTrue(seen.all { it.calendarId == first.id })
    assertTrue(repo.remindersNow(zone).all { it.occurrenceId in firstIds })
    assertEquals(1, repo.commitmentsNow(zone).on(LocalDate.of(2026, 12, 14).toKotlinLocalDate()).count { it.title == "MADE 101 Midterm exam" })
    sql("UPDATE calendar_occurrences SET type_source = 'guess', confidence = 10 WHERE event_uid = 'trash'")
    sql("UPDATE calendar_occurrences SET type_source = 'guess', confidence = 95 WHERE event_uid <> 'trash'")
    assertEquals(listOf(first.id), repo.observeUnsure().first().map { it.calendarId })

    // Moved higher, the other calendar's copy is the one that shows.
    sql("UPDATE calendars SET position = -1 WHERE id = ${second.id}")
    assertTrue(shown().all { it.calendarId == second.id })

    // Hidden in the higher calendar, the lower one's copy shows.
    repo.correct(db.calendars().occurrencesOf(second.id).first { it.eventUid == "exam" }.id, null)
    assertEquals(listOf(first.id), shown().filter { it.eventUid == "exam" }.map { it.calendarId })

    // The same title at the same start, with another UID, is the same event too.
    sql("UPDATE calendars SET position = 5 WHERE id = ${second.id}")
    sql("UPDATE calendar_occurrences SET event_uid = 'other-q1', hidden = 0 WHERE calendar_id = ${second.id} AND event_uid = 'q1'")
    assertEquals(listOf(first.id), shown().filter { it.title == "Quiz 1" }.map { it.calendarId })
  }
}
