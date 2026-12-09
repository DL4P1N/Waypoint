package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** How an item is named in what's kept about it, the same as the PC: "item:12". */
object ItemRefs {
  fun of(item: Item): String = of(item.id)

  fun of(id: Long): String = "item:$id"

  /** The item an "item:12" names, or null for anything else. */
  fun idOf(ref: String): Long? = ref.removePrefix("item:").takeIf { ref.startsWith("item:") }?.toLongOrNull()
}

/**
 * Items just turned down with Not now (Pause on the session card, Not now on a reminder), ported from the PC's
 * NotNowDeclines. For one snooze window afterwards the suggestion and the energy buttons pass over them, so the next
 * thing offered isn't the one just declined. Kept as text in the PC's own form ("2026-12-09T14:15:00|item:12" a line).
 */
object NotNowDeclines {
  /** The PC's preference key. The phone keeps it under the same name. */
  const val PREFERENCE = "not_now_declined"

  /** The same as a reminder's snooze. */
  val WINDOW: Duration = Duration.ofMinutes(15)

  private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

  /** The refs declined less than [WINDOW] ago. */
  fun read(stored: String?, now: LocalDateTime): Set<String> = entries(stored, now).map { it.first }.toSet()

  /** The stored text with one more ref declined now. Anything past its window is dropped. */
  fun add(stored: String?, itemRef: String, now: LocalDateTime): String {
    val kept = entries(stored, now).filter { it.first != itemRef } + (itemRef to now.plus(WINDOW))
    return kept.joinToString("\n") { (ref, until) -> "${format.format(until)}|$ref" }
  }

  /**
   * The declined refs with the parent of any declined step added, since a session started from a step is declined for
   * its whole task. A step under a declined parent is passed over through its parent's ref.
   */
  fun withParents(declined: Set<String>, open: List<Item>): Set<String> {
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
      val until =
        try {
          LocalDateTime.parse(parts[0], format)
        } catch (_: DateTimeParseException) {
          return@mapNotNull null
        }
      if (until.isAfter(now)) parts[1] to until else null
    }
}
