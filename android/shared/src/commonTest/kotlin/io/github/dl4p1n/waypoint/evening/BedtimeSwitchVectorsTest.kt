package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Bedtime reminders switch against the cases the PC runs too (BedtimeSwitchTests.cs), through the store both
 * phones use: what Android sends when it wakes, what the iPhone sets ahead, and Not now's answer. Made-up hours.
 */
class BedtimeSwitchVectorsTest {
  private var now = LocalDateTime(2026, 12, 7, 12, 0)

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.contentOrNull

  @Test
  fun every_shared_case_gives_the_same_reminders() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/evening/bedtime-switch-vectors.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 9, "The shared file should hold at least 9 cases, has ${cases.size}")
    for (case in cases) {
      val name = case.text("name")
      now = LocalDateTime.parse(case.text("now")!!)
      withStore { store ->
        case.text("pick")?.let { store.setPreference("bedtime_reminders", it) }
        (case["choices"] as? JsonObject)?.let { store.setPreference("bedtime_choices", it.toString()) }
        store.local.snoozedUntil = case.text("snoozed_until")?.let(LocalDateTime::parse)

        assertEquals(case.getValue("wind_down").jsonPrimitive.boolean, store.tonight() != null, name)
        assertEquals(case.text("reminds"), store.checkDue().filterIsInstance<EveningNotice.Stage>().singleOrNull()?.task?.name, name)
        assertEquals(case.text("snooze_says"), store.snooze().text, name)
      }
    }
  }

  @Test
  fun off_leaves_nothing_about_bedtime_set_ahead_and_keeps_the_summaries() = withStore { store ->
    now = LocalDateTime(2026, 12, 7, 23, 20)
    store.snooze()
    assertTrue(store.notifications().any { it.kind == NotificationKind.Snooze })
    assertTrue(store.notifications().any { it.kind == NotificationKind.Stage })

    store.setReminders(false)
    assertFalse(store.observeReminders().first())
    assertEquals("off", store.preference("bedtime_reminders"))
    assertEquals(setOf(NotificationKind.Briefing), store.notifications().map { it.kind }.toSet())
    // The alarm has only the briefing left to wake for.
    assertEquals(LocalDateTime(2026, 12, 8, 7, 30), store.nextAt())
    assertNull(store.tonight())
    assertEquals("Bed by 11:15 PM for work.", store.describeTonight())

    store.setReminders(true)
    assertTrue(store.notifications().any { it.kind == NotificationKind.Stage })
  }

  @Test
  fun saving_the_other_bedtime_settings_leaves_the_switch_alone() = withStore { store ->
    store.setReminders(false)
    store.setChoices(BedtimeChoices(sleepHours = 7.5))
    assertFalse(store.bedtimeSettings().reminders)
    assertEquals(7.5, store.bedtimeSettings().sleepHours)
  }

  private fun withStore(test: suspend (EveningStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val store = EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC })
        store.setWorkFromHome(true)
        store.setWeekly(listOf(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY), LocalTime(8, 0), LocalTime(16, 0))
        test(store)
      }
    } finally {
      db.close()
    }
  }
}
