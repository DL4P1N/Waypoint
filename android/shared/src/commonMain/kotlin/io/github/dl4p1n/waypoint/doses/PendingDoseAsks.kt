package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.LocalDateTime

/**
 * The asks a phone that wakes at the time (Android) saw coming ([DoseStore.stillToAsk]), kept in [prefs] between its
 * alarms, so each rings once, at the dose's time. Only one seen before its time is kept: a day another device ended
 * after this phone had already asked isn't asked about again. One that rang stays noted until it's answered or its
 * day is over, so a clock that goes back an hour doesn't ring it twice. Nothing here is synced.
 */
class PendingDoseAsks(private val prefs: KeyValues) {
  /** Takes note of the [asks] still ahead at [now]. One that's answered, or whose day is over, is no longer among them and goes. */
  fun note(asks: List<DoseAsk>, now: LocalDateTime) {
    val kept = load()
    save(asks.mapNotNull { ask -> kept.firstOrNull { it.removePrefix(ASKED) == ask.key } ?: ask.key.takeIf { ask.at.isAfter(now) } })
  }

  /** Those of the [asks] seen coming whose time has come by [now], each handed out once. */
  fun take(asks: List<DoseAsk>, now: LocalDateTime): List<DoseAsk> {
    val kept = load()
    val due = asks.filter { it.key in kept && !it.at.isAfter(now) }
    if (due.isNotEmpty()) save(kept.map { key -> if (due.any { it.key == key }) ASKED + key else key })
    return due
  }

  /** When the next one is, for the alarm, or null when none is waiting. */
  fun nextAt(): LocalDateTime? =
    load().filter { !it.startsWith(ASKED) }.mapNotNull { runCatching { StoredForms.readMoment(it.substringAfter('/')) }.getOrNull() }.minOrNull()

  private fun load(): List<String> = prefs.getString(KEY).orEmpty().lines().filter { it.isNotBlank() }

  private fun save(keys: List<String>) {
    if (keys.isEmpty()) prefs.remove(KEY) else prefs.putString(KEY, keys.distinct().joinToString("\n"))
  }

  companion object {
    const val KEY = "dose_asks_ahead"

    /** Before the key of one that has rung. */
    private const val ASKED = "!"
  }
}
