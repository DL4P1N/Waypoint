package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.StoredForms
import kotlinx.datetime.LocalDateTime

/**
 * Items just turned down with Not now (Pause on the session card, Not now on a reminder), as the PC's NotNowDeclines
 * keeps them. For one snooze window afterwards the suggestion and the energy buttons pass over them, so the next
 * thing offered isn't the one just declined. Kept as text in the PC's own form ("2026-12-09T14:15:00|item:12" a line).
 */
object NotNowDeclines {
  /** The PC's preference key. The phones keep it under the same name. */
  const val PREFERENCE = "not_now_declined"

  /** The same as a reminder's snooze. */
  const val WINDOW_MINUTES = 15L

  /** The refs declined less than [WINDOW_MINUTES] ago. */
  fun read(stored: String?, now: LocalDateTime): Set<String> = entries(stored, now).map { it.first }.toSet()

  /** The stored text with one more ref declined now. Anything past its window is dropped. */
  fun add(stored: String?, itemRef: String, now: LocalDateTime): String {
    val kept = entries(stored, now).filter { it.first != itemRef } + (itemRef to now.plusMinutes(WINDOW_MINUTES))
    return kept.joinToString("\n") { (ref, until) -> "${StoredForms.storeMoment(until)}|$ref" }
  }

  /**
   * The declined refs with the parent of any declined step added, since a session started from a step is declined for
   * its whole task. A step under a declined parent is passed over through its parent's ref.
   */
  fun withParents(declined: Set<String>, open: List<SuggestItem>): Set<String> {
    if (declined.isEmpty()) return declined
    val all = declined.toMutableSet()
    for (item in open) {
      val parent = item.parentItemId ?: continue
      if (ItemRefs.of(item) in declined) all += ItemRefs.of(parent)
    }
    return all
  }

  private fun entries(stored: String?, now: LocalDateTime): List<Pair<String, LocalDateTime>> =
    (stored ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
      val parts = line.split('|', limit = 2)
      if (parts.size != 2 || parts[1].isEmpty()) return@mapNotNull null
      val until = runCatching { StoredForms.readMoment(parts[0]) }.getOrNull() ?: return@mapNotNull null
      if (until > now) parts[1] to until else null
    }
}
