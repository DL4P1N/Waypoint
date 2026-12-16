package io.github.dl4p1n.waypoint.data.evening

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.EveningLocal
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The evening's values in the "evening" file keep working after the update: the old sent-stages set is taken in once. */
class EveningPrefsTest {
  private val morning = LocalDate(2026, 12, 8)

  @Test
  fun the_old_string_set_is_taken_in_once_and_removed() {
    val prefs = MapPreferences()
    prefs.values[EveningPrefs.OLD_SENT] = setOf("2026-12-08|HeadsUp", "2026-12-08|SaveSpot", "2026-12-07|Bed")
    // The rest was always kept under the keys the shared code reads.
    prefs.values["bedtime_snooze"] = "2026-12-07T22:15:00"
    prefs.values["briefing_on"] = false
    prefs.values["last_weekly_reset"] = "2026-12-06"

    val local = EveningPrefs.local(prefs)
    assertFalse(prefs.contains(EveningPrefs.OLD_SENT))
    assertTrue(local.wasSent(morning, BedtimeTask.HeadsUp))
    assertTrue(local.wasSent(morning, BedtimeTask.SaveSpot))
    assertTrue(local.wasSent(LocalDate(2026, 12, 7), BedtimeTask.Bed))
    assertFalse(local.wasSent(morning, BedtimeTask.Bed))
    assertEquals(LocalDateTime(2026, 12, 7, 22, 15), local.snoozedUntil)
    assertFalse(local.briefingOn)
    assertTrue(local.weekOn)
    assertEquals(LocalDate(2026, 12, 6), local.lastWeek)

    // Opened again: nothing more to take in, and what was sent stays sent.
    local.markSent(morning, BedtimeTask.Bed)
    val again = EveningPrefs.local(prefs)
    assertTrue(again.wasSent(morning, BedtimeTask.HeadsUp))
    assertTrue(again.wasSent(morning, BedtimeTask.Bed))
    assertEquals("2026-12-07|Bed\n2026-12-08|Bed\n2026-12-08|HeadsUp\n2026-12-08|SaveSpot", prefs.values[EveningLocal.SENT])
  }

  @Test
  fun a_new_install_starts_empty() {
    val prefs = MapPreferences()
    val local = EveningPrefs.local(prefs)
    assertFalse(local.wasSent(morning, BedtimeTask.HeadsUp))
    assertNull(local.snoozedUntil)
    assertTrue(prefs.values.isEmpty())
  }

  /** SharedPreferences in a map, as the real one keeps them in memory. */
  private class MapPreferences : SharedPreferences {
    val values = HashMap<String, Any?>()

    override fun getAll(): Map<String, *> = HashMap(values)

    override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue

    @Suppress("UNCHECKED_CAST") override fun getStringSet(key: String, defValues: Set<String>?) = values[key] as Set<String>? ?: defValues

    override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue

    override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue

    override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue

    override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue

    override fun contains(key: String) = key in values

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    private inner class Editor : SharedPreferences.Editor {
      private val changes = HashMap<String, Any?>()
      private val removed = HashSet<String>()
      private var clear = false

      override fun putString(key: String, value: String?) = also { changes[key] = value }

      override fun putStringSet(key: String, values: Set<String>?) = also { changes[key] = values?.toSet() }

      override fun putInt(key: String, value: Int) = also { changes[key] = value }

      override fun putLong(key: String, value: Long) = also { changes[key] = value }

      override fun putFloat(key: String, value: Float) = also { changes[key] = value }

      override fun putBoolean(key: String, value: Boolean) = also { changes[key] = value }

      override fun remove(key: String) = also { removed += key }

      override fun clear() = also { clear = true }

      override fun commit(): Boolean {
        apply()
        return true
      }

      override fun apply() {
        if (clear) values.clear()
        removed.forEach(values::remove)
        for ((k, v) in changes) if (v == null) values.remove(k) else values[k] = v
      }
    }
  }
}
