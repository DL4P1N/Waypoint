package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.LocalDateTime

/** What the app says while reminders can't show, the same on both phones. */
object NotificationsOffWords {
  const val OFF = "Notifications are off for Waypoint, so reminders can't show on this phone."

  /** Android's: everything else may show, but its Reminders category is off. */
  const val REMINDERS_OFF = "Reminders are turned off in this phone's settings for Waypoint, so they can't show here."
  const val OPEN_SETTINGS = "Open settings"
  const val ALLOW = "Allow"
}

/**
 * Remembers that reminders couldn't be shown for a while, so the ones that came due then are held and shown once they
 * can be ([MissedReminders]). Kept on the phone in [prefs].
 */
class NotificationsOff(private val prefs: KeyValues) {
  /** When they were first seen to be off, or null while they're on. */
  val since: LocalDateTime? get() = read(SINCE)

  /** When they were last seen to have come back on. */
  private val backAt: LocalDateTime? get() = read(BACK_AT)

  /**
   * Takes note of whether reminders can show ([on]), each time the app looks. When they've just come back on, returns
   * when they were first seen to be off; otherwise null.
   */
  fun look(on: Boolean, now: LocalDateTime): LocalDateTime? {
    val from = since
    if (!on) {
      if (from == null) prefs.putString(SINCE, StoredForms.storeMoment(now)!!)
      return null
    }
    if (from == null) return null
    prefs.putString(BACK_AT, StoredForms.storeMoment(now)!!)
    prefs.remove(SINCE)
    return from
  }

  /** Whether a reminder for [at] that's only now going out was held while they were off. */
  fun held(at: LocalDateTime): Boolean = backAt?.let { at <= it } == true

  private fun read(key: String): LocalDateTime? = runCatching { StoredForms.readMoment(prefs.getString(key)) }.getOrNull()

  companion object {
    const val SINCE = "notifications_off_since"
    const val BACK_AT = "notifications_back_at"
  }
}

/** The reminders that came due while notifications were off: the few still worth a card each, and the rest for one quiet note. */
data class MissedSplit<T>(val cards: List<T>, val note: List<T>)

/**
 * How reminders missed while notifications were off come back: a card each for at most [CARDS] that are still current
 * (due in the last [RECENT_MINUTES], or a dose for today, which come first), and one quiet note naming the rest, so
 * there's never a flood and nothing old looks new.
 */
object MissedReminders {
  const val CARDS = 3
  const val RECENT_MINUTES = 120L

  /** The note's id among the phone's notifications. */
  const val ID = "missed"

  private const val NAMED = 3

  /** [stillOpen] is true for one that's still waiting for its answer today however long ago it came: a dose. */
  fun <T> split(missed: List<T>, now: LocalDateTime, at: (T) -> LocalDateTime, stillOpen: (T) -> Boolean): MissedSplit<T> {
    val current = missed.indices.filter { stillOpen(missed[it]) || at(missed[it]).plusMinutes(RECENT_MINUTES) >= now }
    val cards = current.sortedWith(compareByDescending<Int> { stillOpen(missed[it]) }.thenByDescending { at(missed[it]) }).take(CARDS).toSet()
    return MissedSplit(missed.filterIndexed { i, _ -> i in cards }, missed.filterIndexed { i, _ -> i !in cards })
  }

  fun title(count: Int): String = if (count == 1) "1 reminder came while notifications were off" else "$count reminders came while notifications were off"

  /** "Call Jo, Pay rent, Water plants and 2 more. See To do." */
  fun body(titles: List<String>): String {
    val more = titles.size - NAMED
    return titles.take(NAMED).joinToString(", ") + (if (more > 0) " and $more more" else "") + ". See To do."
  }
}
