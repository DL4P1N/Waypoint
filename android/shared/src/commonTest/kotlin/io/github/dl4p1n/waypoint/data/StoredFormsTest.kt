package io.github.dl4p1n.waypoint.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** The database's text forms, as the PC and the Android app (Formats) write them. */
class StoredFormsTest {
  @Test
  fun writesThePcsForms() {
    assertEquals("2026-03-07", StoredForms.storeDate(LocalDate(2026, 3, 7)))
    assertEquals("09:05", StoredForms.storeTime(LocalTime(9, 5)))
    assertEquals("09:05", StoredForms.storeTime(LocalTime(9, 5, 59)))
    assertEquals("2026-03-07T09:05:00", StoredForms.storeMoment(LocalDateTime(2026, 3, 7, 9, 5)))
    assertEquals("2026-03-07T21:05:09", StoredForms.storeMoment(LocalDateTime(2026, 3, 7, 21, 5, 9, 999_000_000)))
    assertNull(StoredForms.storeDate(null))
    assertNull(StoredForms.storeTime(null))
    assertNull(StoredForms.storeMoment(null))
  }

  @Test
  fun readsThemBack() {
    assertEquals(LocalDate(2026, 12, 31), StoredForms.readDate("2026-12-31"))
    assertEquals(LocalTime(23, 59), StoredForms.readTime("23:59"))
    assertEquals(LocalDateTime(2026, 12, 31, 23, 59, 1), StoredForms.readMoment("2026-12-31T23:59:01"))
    assertNull(StoredForms.readDate(null))
    assertNull(StoredForms.readTime(null))
    assertNull(StoredForms.readMoment(null))
  }

  @Test
  fun refusesOtherForms() {
    assertFailsWith<IllegalArgumentException> { StoredForms.readTime("9:05") }
    assertFailsWith<IllegalArgumentException> { StoredForms.readMoment("2026-12-31T23:59") }
  }
}
