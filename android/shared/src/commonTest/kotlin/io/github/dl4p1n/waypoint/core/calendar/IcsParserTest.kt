package io.github.dl4p1n.waypoint.core.calendar

import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTimedValue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/** Cases beyond the shared vectors. Everything here is made up. */
class IcsParserTest {
  private val zone = TimeZone.of("America/Chicago")
  private val now = Instant.parse("2026-12-08T18:00:00Z")
  private val parser = IcsParser(SharedFiles.rules, SharedFiles.windowsZones)

  private fun calendar(vararg events: String, header: String = "") =
    "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n$header" + events.joinToString("") { "BEGIN:VEVENT\r\n$it\r\nEND:VEVENT\r\n" } + "END:VCALENDAR\r\n"

  @Test
  fun a_file_with_bare_line_feeds_reads_the_same() {
    val crlf = SharedFiles.text("tests/ics/google.ics")
    val lf = crlf.replace("\r\n", "\n")
    assertEquals(parser.read(crlf, zone, now), parser.read(lf, zone, now))
  }

  @Test
  fun more_than_5000_occurrences_keeps_the_first_5000_and_says_so() {
    val events = (0 until 5001).map { index ->
      "UID:many-$index\r\nDTSTART:20261210T${(index % 24).toString().padStart(2, '0')}0000Z\r\nSUMMARY:Thing $index"
    }
    val read = parser.read(calendar(*events.toTypedArray()), zone, now)
    assertEquals(IcsParser.MAX_OCCURRENCES, read.occurrences.size)
    assertTrue(read.tooMany)
  }

  @Test
  fun a_line_in_900000_folds_is_joined_in_moments() {
    val folds = buildString {
      append("UID:folded\r\nDTSTART:20261210T150000Z\r\nSUMMARY:Made up\r\nDESCRIPTION:a")
      repeat(899_999) { append("\r\n a") }
    }
    val (read, took) = measureTimedValue { parser.read(calendar(folds), zone, now) }
    // Copying the whole line for each fold took minutes.
    assertTrue(took < 20.seconds, "Reading took $took")
    assertEquals(900_000, read.occurrences.single().description!!.length)
  }

  @Test
  fun lines_blocks_and_events_past_the_limits_are_refused() {
    val long = calendar("UID:a\r\nDTSTART:20261210\r\nDESCRIPTION:" + "a".repeat(IcsLimits.LINE_LENGTH))
    assertFailsWith<CalendarTooBigException> { parser.read(long, zone, now) }
    assertFailsWith<CalendarTooBigException> { parser.read("BEGIN:VCALENDAR\r\n" + "A:\r\n".repeat(IcsLimits.LINES), zone, now) }
    assertFailsWith<CalendarTooBigException> { parser.read("BEGIN:VCALENDAR\r\n" + "BEGIN:X\r\n".repeat(IcsLimits.DEPTH), zone, now) }

    val most = "BEGIN:VCALENDAR\r\n" + "BEGIN:VEVENT\r\nEND:VEVENT\r\n".repeat(IcsLimits.EVENTS)
    val (read, took) = measureTimedValue { parser.read(most + "END:VCALENDAR\r\n", zone, now) }
    assertEquals(emptyList(), read.occurrences)
    // None has an id, a start or a title, so each is numbered after the last. Counting up from 2 for every one took minutes.
    assertTrue(took < 20.seconds, "Reading took $took")
    assertFailsWith<CalendarTooBigException> { parser.read(most + "BEGIN:VEVENT\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n", zone, now) }
  }

  @Test
  fun rules_and_texts_that_take_too_much_are_refused() {
    val old = (0 until 5_000).map { "UID:old-$it\r\nDTSTART:17600101\r\nRRULE:FREQ=DAILY;COUNT=2000000000;BYDAY=MO,TU,WE,TH,FR,SA,SU\r\nSUMMARY:Made up" }
    assertFailsWith<CalendarTooBigException> { parser.read(calendar(*old.toTypedArray()), zone, now) }

    val long = (0 until 2).map { "UID:daily-$it\r\nDTSTART:20261210\r\nRRULE:FREQ=DAILY\r\nDESCRIPTION:" + "a".repeat(200_000) }
    assertFailsWith<CalendarTooBigException> { parser.read(calendar(*long.toTypedArray()), zone, now) }
  }

  @Test
  fun a_busy_calendar_is_well_inside_the_limits() {
    val events = (0 until 2_000).map {
      "UID:weekly-$it\r\nDTSTART:20220103T150000Z\r\nRRULE:FREQ=WEEKLY;COUNT=999\r\nSUMMARY:Made up $it\r\nDESCRIPTION:" + "a".repeat(400)
    }
    val read = parser.read(calendar(*events.toTypedArray()), zone, now, IcsLimits.WORK / 2)
    assertTrue(read.tooMany)
    assertEquals(IcsParser.MAX_OCCURRENCES, read.occurrences.size)
  }

  @Test
  fun a_title_is_cut_rather_than_refused_and_many_unknown_zones_show_as_a_few() {
    val events = (0 until 50).map { "UID:zone-$it\r\nDTSTART;TZID=Made Up $it${"x".repeat(300)}:20261210T090000\r\nSUMMARY:" + "[".repeat(5_000) }
    val read = parser.read(calendar(*events.toTypedArray()), zone, now)
    assertEquals(50, read.occurrences.size)
    assertTrue(read.occurrences.all { it.title.length == IcsLimits.TITLE_LENGTH })
    assertEquals(IcsLimits.SHOWN_ZONES, read.unknownZones.size)
    assertTrue(read.unknownZones.all { it.length == IcsLimits.SHOWN_ZONE_NAME })
  }

  @Test
  fun skipping_to_the_window_gives_the_same_dates_as_walking_there() {
    val start = LocalDate(2019, 1, 31)
    val from = LocalDate(2026, 11, 6)
    val last = LocalDate(2027, 6, 8)
    val rules = listOf(
      "FREQ=DAILY", "FREQ=DAILY;INTERVAL=9;BYDAY=MO,FR", "FREQ=WEEKLY", "FREQ=WEEKLY;INTERVAL=3;BYDAY=SU,TU;WKST=SU",
      "FREQ=MONTHLY", "FREQ=MONTHLY;INTERVAL=5;BYDAY=-1FR", "FREQ=MONTHLY;BYMONTHDAY=-1,15", "FREQ=YEARLY", "FREQ=YEARLY;BYMONTH=11;BYDAY=4TH",
    )
    for (text in rules) {
      fun dates(skipTo: LocalDate?) = buildList { RecurrenceRule.parse(text).dates(start, last, skipTo) { add(it); true } }.filter { it in from..last }
      assertEquals(dates(null), dates(from), text)
    }
  }

  @Test
  fun an_unknown_calendar_zone_is_reported_and_the_device_zone_used() {
    val read = parser.read(
      calendar("UID:a\r\nDTSTART:20261210T090000\r\nSUMMARY:Coffee", header = "X-WR-TIMEZONE:Nowhere/Made_Up\r\n"),
      zone,
      now,
    )
    assertEquals(listOf("Nowhere/Made_Up"), read.unknownZones)
    assertEquals(Instant.parse("2026-12-10T15:00:00Z"), read.occurrences.single().start)
  }

  /** A daily whole-day series from January 4 whose last day is January 6, by how its UNTIL is written, as on the PC. */
  @Test
  fun a_whole_day_series_ends_on_its_last_day_in_every_zone() {
    val untils =
      listOf(
        "America/Los_Angeles" to "20270106T000000Z", "America/Los_Angeles" to "20270106T080000Z", "America/Los_Angeles" to "20270107T075959Z",
        "America/Los_Angeles" to "20270106T000000", "Pacific/Honolulu" to "20270106T000000Z", "Pacific/Honolulu" to "20270106T235959Z",
        "UTC" to "20270106T000000Z", "UTC" to "20270106T235959Z", "Europe/Berlin" to "20270106T000000Z", "Europe/Berlin" to "20270105T230000Z",
        "Europe/Berlin" to "20270106T225959Z", "Asia/Kolkata" to "20270106T000000Z", "Asia/Kolkata" to "20270105T183000Z",
        "Pacific/Auckland" to "20270106T000000Z", "Pacific/Auckland" to "20270105T110000Z", "Pacific/Auckland" to "20270106T105959Z", "Pacific/Auckland" to "20270106",
      )
    for ((where, until) in untils) {
      val read = parser.read(calendar("UID:a\r\nDTSTART;VALUE=DATE:20270104\r\nRRULE:FREQ=DAILY;UNTIL=$until\r\nSUMMARY:Fair"), TimeZone.of(where), now)
      assertEquals(listOf("20270104", "20270105", "20270106"), read.occurrences.map { it.occurrence }, "$until in $where")
    }
  }

  @Test
  fun the_newest_version_of_an_event_listed_twice_counts_even_when_it_was_cancelled() {
    val event = "DTSTART;VALUE=DATE:20261218\r\nSUMMARY:Shift"
    assertEquals(emptyList(), parser.read(calendar("UID:a\r\nSEQUENCE:1\r\n$event", "UID:a\r\nSEQUENCE:2\r\n$event\r\nSTATUS:CANCELLED"), zone, now).occurrences)
  }

  @Test
  fun an_event_with_no_title_is_read_as_no_title() {
    val read = parser.read(calendar("UID:a\r\nDTSTART;VALUE=DATE:20261218"), zone, now).occurrences.single()
    assertEquals("(No title)" to "(No title)", read.title to read.summary)
  }

  @Test
  fun an_event_with_no_start_is_left_out() {
    val read = parser.read(calendar("UID:a\r\nSUMMARY:No time", "UID:b\r\nDTSTART:20261210\r\nSUMMARY:Has a day"), zone, now)
    assertEquals(listOf("b"), read.occurrences.map { it.uid })
    assertFalse(read.partialRepeats)
  }

  @Test
  fun read_events_go_straight_into_the_guesser() {
    val read = parser.read(SharedFiles.text("tests/ics/canvas.ics"), zone, now)
    val paper = read.occurrences.single { it.uid == "event-assignment-1001" }
    val canvas = GuessCalendar("Canvas", "school.instructure.com", EventType.Deadline)

    val guess = SharedFiles.guesser.guess(paper.toGuessEvent(zone), canvas)

    assertEquals("Paper 2 outline [ENGL 101]", paper.summary)
    assertEquals(EventType.Deadline, guess.type)
    assertEquals(100, guess.confidence)
  }

  @Test
  fun an_all_day_event_guesses_with_its_dates() {
    val read = parser.read(SharedFiles.text("tests/ics/outlook.ics"), zone, now)
    val closed = read.occurrences.single { it.title == "Office closed" }

    val guess = SharedFiles.guesser.guess(closed.toGuessEvent(zone), GuessCalendar("Family"))

    // Two days: S4 gives Event 3, plus the base 1.
    assertEquals(4, guess.points.getValue(EventType.Event))
  }
}
