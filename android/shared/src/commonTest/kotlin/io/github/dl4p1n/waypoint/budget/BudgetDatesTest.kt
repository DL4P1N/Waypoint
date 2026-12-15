package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

/** The java.time steps the shared budget stands in for, each giving what java.time gives. */
class BudgetDatesTest {
  private val denver = TimeZone.of("America/Denver")

  @Test
  fun moments_are_written_in_the_pcs_round_trip_form() {
    assertEquals("2026-12-08T09:15:00.0000000-07:00", roundTripMoment(LocalDateTime(2026, 12, 8, 9, 15, 0), denver))
    assertEquals("2026-07-08T09:15:30.1234567-06:00", roundTripMoment(LocalDateTime(2026, 7, 8, 9, 15, 30, 123_456_789), denver))
    assertEquals("2026-12-08T09:15:00.0000000+00:00", roundTripMoment(LocalDateTime(2026, 12, 8, 9, 15, 0), TimeZone.UTC))
    // A wall time in the spring gap moves forward by the gap, as ZonedDateTime.of does.
    assertEquals("2026-03-08T03:30:00.0000000-06:00", roundTripMoment(LocalDateTime(2026, 3, 8, 2, 30, 0), denver))
    assertEquals("2026-12-08T09:05:07", wallMoment(LocalDateTime(2026, 12, 8, 9, 5, 7, 900_000_000)))
  }

  @Test
  fun offset_moments_read_as_offset_date_time_reads_them() {
    val at = Instant.parse("2026-12-08T16:15:00Z")
    assertEquals(at, parseOffsetMoment("2026-12-08T09:15:00.0000000-07:00"))
    assertEquals(at, parseOffsetMoment("2026-12-08T09:15-07:00"))
    assertEquals(at, parseOffsetMoment("2026-12-08T16:15Z"))
    assertNull(parseOffsetMoment("2026-12-08T09:15:00"))
    assertEquals(LocalDateTime(2026, 12, 8, 9, 15), BudgetText.wallTime("2026-12-08T10:15-06:00", denver))
    assertEquals(LocalDateTime(2026, 12, 8, 0, 0), BudgetText.wallTime("2026-12-08", denver))
    assertEquals(LocalDateTime(2026, 12, 8, 9, 15), BudgetText.wallTime("2026-12-08 09:15", denver))
  }

  @Test
  fun dates_step_as_java_time_steps_them() {
    assertEquals(LocalDate(2027, 2, 28), LocalDate(2027, 1, 31).plusMonths(1))
    assertEquals(LocalDate(2028, 2, 29), LocalDate(2028, 3, 31).minusMonths(1))
    assertEquals(LocalDate(2026, 12, 1), LocalDate(2026, 12, 25).withDayOfMonth(1))
    assertEquals(20430L, LocalDate(2025, 12, 8).toEpochDay())
    assertEquals(LocalDateTime(2026, 12, 7, 9, 0), LocalDateTime(2026, 12, 8, 9, 0).minusDays(1))
    assertEquals(LocalDateTime(2026, 12, 7, 23, 0), LocalDateTime(2026, 12, 8, 1, 0).minusHours(2))
    assertEquals(36, randomUid().length)
  }
}
