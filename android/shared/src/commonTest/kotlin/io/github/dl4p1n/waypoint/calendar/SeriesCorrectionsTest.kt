package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.CalendarEntity
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.calendar.TypeRuleEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.week.WeekStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/**
 * What is this? and Remind me before on the database as the iPhone opens it, as the Android app's ScheduleRepository
 * does them, and the commitments Home reads. Made-up calendar; Dec 7 2026 is a Monday, and the phone is in Chicago.
 */
class SeriesCorrectionsTest {
  private val now = LocalDateTime(2026, 12, 7, 12, 0, 0)
  private val zone = TimeZone.of("America/Chicago")
  private var changes = 0

  private fun occurrence(calendar: Long, uid: String, title: String, date: String, start: String, type: String = "Event") =
    OccurrenceEntity(
      calendarId = calendar, eventUid = uid, occurrence = date, title = title, allDay = false, startAt = start, endAt = start,
      date = date, type = type, guess = type, confidence = 60, typeSource = "guess",
    )

  private suspend fun fill(db: WaypointDatabase): Long {
    val calendar = db.calendars().insert(CalendarEntity(name = "Made-up club", host = "calendar.example.com", position = 0, addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(
      listOf(
        occurrence(calendar, "book-1", "Book club", "2026-12-08", "2026-12-09T00:00:00Z"),
        occurrence(calendar, "book-1", "Book club", "2026-12-15", "2026-12-16T00:00:00Z"),
        // Another series with the same title, so Also for 1 like it is offered.
        occurrence(calendar, "book-2", "Book club", "2026-12-10", "2026-12-11T00:00:00Z"),
      )
    )
    return calendar
  }

  private suspend fun typesOf(db: WaypointDatabase, calendar: Long, uid: String) =
    db.calendars().occurrencesOf(calendar).filter { it.eventUid == uid }.map { it.type to it.hidden }.distinct()

  @Test
  fun whatIsThisTypesTheWholeSeriesAndUndoPutsItBack() = withStore { db, corrections ->
    val calendar = fill(db)
    val first = db.calendars().occurrencesOf(calendar).first { it.eventUid == "book-1" }
    val reply = assertNotNull(corrections.correct(first.id, EventType.Appointment))
    assertEquals(CalendarCorrections.typed("Book club", EventType.Appointment), reply.text)
    assertEquals(listOf("Appointment" to false), typesOf(db, calendar, "book-1"))
    assertEquals(listOf("Event" to false), typesOf(db, calendar, "book-2"))
    assertEquals("series", db.typeRules().liveFor(calendar).single().scope)
    assertTrue(changes > 0)

    val also = assertNotNull(reply.also)
    assertEquals(CalendarCorrections.alsoFor(1), also.label)
    val more = also.run()
    assertEquals(CalendarCorrections.moreTyped(1, EventType.Appointment), more.text)
    assertEquals(listOf("Appointment" to false), typesOf(db, calendar, "book-2"))
    more.undo!!()
    assertEquals(listOf("Event" to false), typesOf(db, calendar, "book-2"))

    reply.undo!!()
    assertEquals(listOf("Event" to false), typesOf(db, calendar, "book-1"))
    assertTrue(db.typeRules().liveFor(calendar).isEmpty())
  }

  @Test
  fun hideThisSeriesHidesItsOccurrences() = withStore { db, corrections ->
    val calendar = fill(db)
    val first = db.calendars().occurrencesOf(calendar).first { it.eventUid == "book-1" }
    assertEquals(CalendarCorrections.hid("Book club"), corrections.correct(first.id, null)?.text)
    assertTrue(typesOf(db, calendar, "book-1").all { it.second })
    assertTrue(db.typeRules().liveFor(calendar).single().hidden)
  }

  @Test
  fun remindMeBeforeKeepsOneRuleForTheSeries() = withStore { db, corrections ->
    val calendar = fill(db)
    val first = db.calendars().occurrencesOf(calendar).first { it.eventUid == "book-1" }
    assertNull(corrections.seriesRemindBefore(first.id))
    // No reminder with nothing set changes nothing.
    assertEquals(CalendarCorrections.notReminding("Book club"), corrections.remindBefore(first.id, null)?.text)
    assertTrue(db.typeRules().liveFor(calendar).isEmpty())

    val reply = assertNotNull(corrections.remindBefore(first.id, 60))
    assertEquals(CalendarCorrections.reminding("Book club", 60), reply.text)
    assertEquals(60, corrections.seriesRemindBefore(first.id))

    // A type set afterwards keeps the reminder; No reminder then keeps the type.
    corrections.correct(first.id, EventType.Appointment)
    assertEquals(60, corrections.seriesRemindBefore(first.id))
    corrections.remindBefore(first.id, null)
    val rule = db.typeRules().liveFor(calendar).single()
    assertEquals("Appointment" to null, rule.type to rule.remindBefore)

    // With nothing left to do, the rule goes.
    val bare = db.typeRules().find(rule.id)!!
    db.typeRules().update(bare.copy(type = null))
    corrections.remindBefore(first.id, null)
    assertFalse(db.typeRules().find(calendar, TypeRuleEntity.SERIES, "book-1")!!.live)
  }

  @Test
  fun undoOfANewReminderTakesTheRuleAway() = withStore { db, corrections ->
    val calendar = fill(db)
    val first = db.calendars().occurrencesOf(calendar).first { it.eventUid == "book-1" }
    corrections.remindBefore(first.id, CalendarCorrections.EVENING_BEFORE)!!.undo!!()
    assertNull(corrections.seriesRemindBefore(first.id))
  }

  private val whole = "club@google.com"
  private val split = "club_R20261215T180000@google.com"

  /** A series Google split in two with "this and following", with the same title. Gives an occurrence of each. */
  private suspend fun fillSplit(db: WaypointDatabase): Triple<Long, Long, Long> {
    val calendar = db.calendars().insert(CalendarEntity(name = "Made-up club", host = "calendar.example.com", position = 0, addedAt = "2026-11-01T09:00:00"))
    db.calendars().insertOccurrences(
      listOf(occurrence(calendar, whole, "Book club", "2026-12-08", "2026-12-09T00:00:00Z"), occurrence(calendar, split, "Book club", "2026-12-15", "2026-12-16T00:00:00Z"))
    )
    val rows = db.calendars().occurrencesOf(calendar).associate { it.eventUid to it.id }
    return Triple(calendar, rows.getValue(whole), rows.getValue(split))
  }

  @Test
  fun whatWasSaidAboutASeriesGoesOnForThePartSplitOffIt() = withStore { db, corrections ->
    val (calendar, first, later) = fillSplit(db)
    val reply = assertNotNull(corrections.correct(first, EventType.Appointment))
    assertNull(reply.also, "The later part follows it already")
    corrections.remindBefore(first, 30)
    assertEquals(listOf("Appointment" to false), typesOf(db, calendar, split))
    assertEquals(30, corrections.seriesRemindBefore(later))

    corrections.correct(first, null)
    assertEquals(listOf("Appointment" to true), typesOf(db, calendar, split))
    corrections.show(db.typeRules().liveFor(calendar).single())
    assertEquals(listOf("Appointment" to false), typesOf(db, calendar, split))
  }

  @Test
  fun whatIsSaidAboutTheSplitPartCountsThereAndLeavesTheSeriesAlone() = withStore { db, corrections ->
    val (calendar, first, later) = fillSplit(db)
    corrections.correct(first, EventType.Class)
    corrections.remindBefore(first, 30)

    // No reminder on the later part: it stays a class, and the series keeps its reminder.
    val none = assertNotNull(corrections.remindBefore(later, null))
    corrections.applyNow(calendar)
    assertNull(corrections.seriesRemindBefore(later))
    assertEquals(30, corrections.seriesRemindBefore(first))
    assertEquals(listOf("Class" to false), typesOf(db, calendar, split))
    none.undo!!()
    assertEquals(30, corrections.seriesRemindBefore(later))

    val pick = assertNotNull(corrections.correct(later, EventType.Appointment))
    assertEquals(listOf("Class" to false) to listOf("Appointment" to false), typesOf(db, calendar, whole) to typesOf(db, calendar, split))
    assertEquals(30, corrections.seriesRemindBefore(later))
    pick.undo!!()
    assertEquals(listOf("Class" to false), typesOf(db, calendar, split))
  }

  @Test
  fun aSplitPartShownAgainShowsEvenWhenTheSeriesIsHidden() = withStore { db, corrections ->
    val (calendar, first, later) = fillSplit(db)
    corrections.correct(later, null)
    assertEquals(listOf("Event" to false), typesOf(db, calendar, whole))
    corrections.correct(first, null)

    corrections.show(db.typeRules().find(calendar, TypeRuleEntity.SERIES, split)!!)
    assertEquals(listOf(true) to listOf(false), typesOf(db, calendar, whole).map { it.second } to typesOf(db, calendar, split).map { it.second })

    // A choice of no reminder there with nothing else said still keeps the series' rule away.
    corrections.remindBefore(later, null)
    assertTrue(db.typeRules().find(calendar, TypeRuleEntity.SERIES, split)!!.live)
  }

  @Test
  fun homeReadsTheNextCommitment() = withStore { db, _ ->
    val calendar = fill(db)
    // An appointment counts; the plain Book club events don't.
    db.calendars().insertOccurrences(listOf(occurrence(calendar, "dentist", "Made-up dentist", "2026-12-09", "2026-12-09T15:00:00Z", "Appointment")))
    db.regularSchedule().insert(RegularEntryEntity(name = "Made-up lab", type = "Class", days = "Thursday", startTime = "10:00", endTime = "11:00", addedAt = "2026-11-01T09:00:00"))
    val week = WeekStore(db, SharedFiles.rules, { now }, { zone })
    val commitments = week.observeCommitments(now.date).first()
    val next = assertNotNull(commitments.next(Instant.parse("2026-12-07T18:00:00Z")))
    assertEquals("Made-up dentist", next.title)
    assertEquals(listOf("Made-up lab"), commitments.on(LocalDate(2026, 12, 10)).map { it.title })
  }

  private fun withStore(block: suspend (WaypointDatabase, SeriesCorrections) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, SeriesCorrections(db, SharedFiles.rules, { now }, afterChange = { changes++ })) }
    } finally {
      db.close()
    }
  }
}
