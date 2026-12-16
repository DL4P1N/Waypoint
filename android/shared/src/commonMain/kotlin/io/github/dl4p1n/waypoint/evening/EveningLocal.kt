package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.prefs.getBoolean
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * What stays on this phone: the bedtime stages it sent and the snooze (the PC's bedtime_sent and bedtime_snooze, which
 * never sync), when each summary last went out, and the summaries' switches. All in [KeyValues] (NSUserDefaults on the
 * iPhone), so none of it is in the database that syncs. As the Android app's EveningLocal, except that the sent stages
 * are one text value (KeyValues has no string sets), under a key of their own so it never meets Android's string set.
 */
class EveningLocal(private val prefs: KeyValues) : BedtimeLog, SummaryLog {
  override var snoozedUntil: LocalDateTime?
    get() = prefs.getString(SNOOZE)?.let { runCatching { StoredForms.readMoment(it) }.getOrNull() }
    set(value) = if (value == null) prefs.remove(SNOOZE) else prefs.putString(SNOOZE, StoredForms.storeMoment(value)!!)

  override fun wasSent(morning: LocalDate, task: BedtimeTask): Boolean = key(morning, task) in sent()

  override fun markSent(morning: LocalDate, task: BedtimeTask) {
    val oldest = morning.minusDays(NIGHTS_KEPT)
    val kept = sent().filter { runCatching { !LocalDate.parse(it.substringBefore('|')).isBefore(oldest) }.getOrDefault(false) }.toMutableSet()
    kept += key(morning, task)
    prefs.putString(SENT, kept.sorted().joinToString("\n"))
  }

  /**
   * Takes in stages sent before this phone kept them here: the Android app's earlier "bedtime_sent" string set, read
   * once when it opens, so a stage already sent isn't sent again. Lines that aren't "<morning>|<task>" are dropped;
   * old nights drop off at the next [markSent], as always.
   */
  fun adoptSent(old: Collection<String>) {
    val lines = old.filter { line -> runCatching { LocalDate.parse(line.substringBefore('|')); BedtimeTask.valueOf(line.substringAfter('|')) }.isSuccess }
    if (lines.isEmpty()) return
    prefs.putString(SENT, (sent() + lines).sorted().joinToString("\n"))
  }

  /** Ends tonight's stages, as the PC's Dismiss. The next night starts as usual. */
  fun skipNight(morning: LocalDate) {
    for (task in BedtimeTask.entries) markSent(morning, task)
    snoozedUntil = null
  }

  override var briefingOn: Boolean
    get() = prefs.getBoolean(BRIEFING_ON, true)
    set(value) = prefs.putBoolean(BRIEFING_ON, value)

  override var weekOn: Boolean
    get() = prefs.getBoolean(WEEK_ON, true)
    set(value) = prefs.putBoolean(WEEK_ON, value)

  override var lastBriefing: LocalDate?
    get() = readDate(LAST_BRIEFING)
    set(value) = writeDate(LAST_BRIEFING, value)

  override var lastWeek: LocalDate?
    get() = readDate(LAST_WEEK)
    set(value) = writeDate(LAST_WEEK, value)

  private fun readDate(key: String): LocalDate? = prefs.getString(key)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

  private fun writeDate(key: String, value: LocalDate?) = if (value == null) prefs.remove(key) else prefs.putString(key, value.toString())

  private fun sent(): Set<String> = prefs.getString(SENT)?.split('\n')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

  private fun key(morning: LocalDate, task: BedtimeTask) = "$morning|${task.name}"

  companion object {
    /** As the PC keeps 14 nights of check-offs. */
    const val NIGHTS_KEPT = 14L

    const val SENT = "bedtime_sent_lines"
    const val SNOOZE = "bedtime_snooze"
    const val BRIEFING_ON = "briefing_on"
    const val WEEK_ON = "week_summary_on"
    const val LAST_BRIEFING = "last_briefing"
    const val LAST_WEEK = "last_weekly_reset"
  }
}
