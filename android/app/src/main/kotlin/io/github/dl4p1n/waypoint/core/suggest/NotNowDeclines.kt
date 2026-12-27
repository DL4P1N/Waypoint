package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import java.time.Duration
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import io.github.dl4p1n.waypoint.suggest.ItemRefs as SharedItemRefs
import io.github.dl4p1n.waypoint.suggest.NotNowDeclines as SharedDeclines

/** How an item is named in what's kept about it, the same as the PC: "item:12". */
object ItemRefs {
  fun of(item: Item): String = of(item.id)

  fun of(id: Long): String = SharedItemRefs.of(id)

  /** The item an "item:12" names, or null for anything else. */
  fun idOf(ref: String): Long? = SharedItemRefs.idOf(ref)
}

/**
 * Items just turned down with Not now (Pause on the session card, Not now on a reminder), as the PC's NotNowDeclines
 * keeps them. For one snooze window afterwards the suggestion and the energy buttons pass over them, so the next
 * thing offered isn't the one just declined. Kept as text in the PC's own form ("2026-12-09T14:15:00|item:12" a line).
 * The rules are the shared NotNowDeclines'.
 */
object NotNowDeclines {
  /** The PC's preference key. The phone keeps it under the same name. */
  const val PREFERENCE = SharedDeclines.PREFERENCE

  /** The same as a reminder's snooze. */
  val WINDOW: Duration = Duration.ofMinutes(SharedDeclines.WINDOW_MINUTES)

  /** The refs declined less than [WINDOW] ago. */
  fun read(stored: String?, now: LocalDateTime): Set<String> = SharedDeclines.read(stored, now.toKotlinLocalDateTime())

  /** The stored text with one more ref declined now. Anything past its window is dropped. */
  fun add(stored: String?, itemRef: String, now: LocalDateTime): String = SharedDeclines.add(stored, itemRef, now.toKotlinLocalDateTime())

  /**
   * The declined refs with the parent of any declined step added, since a session started from a step is declined for
   * its whole task. A step under a declined parent is passed over through its parent's ref.
   */
  fun withParents(declined: Set<String>, open: List<Item>): Set<String> = SharedDeclines.withParents(declined, open.map { it.toSuggest() })
}
