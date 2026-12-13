package io.github.dl4p1n.waypoint.core.calendar

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlin.test.assertEquals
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
  fun an_unknown_calendar_zone_is_reported_and_the_device_zone_used() {
    val read = parser.read(
      calendar("UID:a\r\nDTSTART:20261210T090000\r\nSUMMARY:Coffee", header = "X-WR-TIMEZONE:Nowhere/Made_Up\r\n"),
      zone,
      now,
    )
    assertEquals(listOf("Nowhere/Made_Up"), read.unknownZones)
    assertEquals(Instant.parse("2026-12-10T15:00:00Z"), read.occurrences.single().start)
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
