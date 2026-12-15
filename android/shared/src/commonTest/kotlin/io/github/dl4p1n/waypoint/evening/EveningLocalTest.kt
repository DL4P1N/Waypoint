package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** What stays on the phone for the evening, in KeyValues, as the Android app's EveningLocal keeps it in SharedPreferences. */
class EveningLocalTest {
  private val prefs = MemoryKeyValues()
  private val local = EveningLocal(prefs)
  private val morning = LocalDate(2026, 12, 8)

  @Test
  fun stages_are_sent_once_per_night_and_old_nights_drop_off() {
    assertFalse(local.wasSent(morning, BedtimeTask.HeadsUp))
    local.markSent(morning, BedtimeTask.HeadsUp)
    assertTrue(local.wasSent(morning, BedtimeTask.HeadsUp))
    assertFalse(local.wasSent(morning, BedtimeTask.Bed))
    assertTrue(EveningLocal(prefs).wasSent(morning, BedtimeTask.HeadsUp))

    // Fifteen nights on, the first night is past the 14 kept.
    local.markSent(LocalDate(2026, 12, 23), BedtimeTask.Bed)
    assertFalse(local.wasSent(morning, BedtimeTask.HeadsUp))
    assertTrue(local.wasSent(LocalDate(2026, 12, 23), BedtimeTask.Bed))
  }

  @Test
  fun skipping_a_night_sends_every_stage_and_drops_the_snooze() {
    local.snoozedUntil = LocalDateTime(2026, 12, 7, 23, 30)
    assertEquals(LocalDateTime(2026, 12, 7, 23, 30), EveningLocal(prefs).snoozedUntil)
    local.skipNight(morning)
    assertTrue(BedtimeTask.entries.all { local.wasSent(morning, it) })
    assertNull(local.snoozedUntil)
  }

  @Test
  fun the_summaries_are_on_until_turned_off_and_remember_when_they_went() {
    assertTrue(local.briefingOn)
    assertTrue(local.weekOn)
    local.briefingOn = false
    assertFalse(EveningLocal(prefs).briefingOn)
    local.lastBriefing = morning
    local.lastWeek = LocalDate(2026, 12, 6)
    assertEquals(morning, EveningLocal(prefs).lastBriefing)
    assertEquals(LocalDate(2026, 12, 6), EveningLocal(prefs).lastWeek)
    local.lastBriefing = null
    assertNull(local.lastBriefing)
  }

  @Test
  fun unreadable_values_count_as_nothing() {
    prefs.putString(EveningLocal.SNOOZE, "soon")
    prefs.putString(EveningLocal.LAST_BRIEFING, "yesterday")
    assertNull(local.snoozedUntil)
    assertNull(local.lastBriefing)
  }
}
