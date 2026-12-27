package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.data.itemKind
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/*
 * The suggestion at the top of To do and the energy buttons under it, for both phones: what to suggest and why
 * (NextAction), I have 15 minutes and Low energy (EnergyPicks), what was just turned down (NotNowDeclines) and what's
 * learned from history (SuggestionHabits). They're the PC's rules (src/Waypoint.Core/Capture), and all three run the
 * cases in shared/suggest/vectors.json. The Android app reads its java.time items through these too
 * (its core/suggest), and the iPhone reads the database's rows (SuggestionModel).
 */

/**
 * One To do item as the suggestion reads it: only what the rules look at. [kind] is null for a kind this phone doesn't
 * know (the PC also has Note and Expense), which is never suggested. [repeats] is a schedule it comes back on.
 */
data class SuggestItem(
  val id: Long,
  val kind: ItemKind?,
  val title: String,
  val dueDate: LocalDate? = null,
  val dueTime: LocalTime? = null,
  val endTime: LocalTime? = null,
  val done: Boolean = false,
  val canceled: Boolean = false,
  val parentItemId: Long? = null,
  val repeats: Boolean = false,
)

/** A database row as the suggestion reads it. A date or time that can't be read counts as none. */
fun ItemEntity.toSuggestItem(): SuggestItem =
  SuggestItem(
    id = id,
    kind = itemKind,
    title = title,
    dueDate = runCatching { dueOn }.getOrNull(),
    dueTime = runCatching { dueAt }.getOrNull(),
    endTime = runCatching { endsAt }.getOrNull(),
    done = done,
    canceled = canceled,
    parentItemId = parentItemId,
    repeats = Recurrence.parse(recurrence) != null,
  )

/** How an item is named in what's kept about it, the same as the PC: "item:12". */
object ItemRefs {
  fun of(item: SuggestItem): String = of(item.id)

  fun of(id: Long): String = "item:$id"

  /** The item an "item:12" names, or null for anything else. */
  fun idOf(ref: String): Long? = ref.removePrefix("item:").takeIf { ref.startsWith("item:") }?.toLongOrNull()
}
