package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The add and edit form's draft as text, for a phone that ends the app while the form is open and has to fill it in again. */
object ItemDraftText {
  @Serializable
  private data class Saved(
    val kind: ItemKind,
    val title: String,
    val date: String? = null,
    val time: String? = null,
    val endTime: String? = null,
    val repeatUnit: RecurrenceUnit? = null,
    val repeatInterval: Int = 1,
    val remindBeforeMinutes: Int? = null,
    val keepReminding: Boolean = false,
  )

  private val json = Json { ignoreUnknownKeys = true }

  fun write(draft: ItemDraft): String =
    json.encodeToString(
      Saved.serializer(),
      Saved(
        draft.kind,
        draft.title,
        draft.date?.toString(),
        draft.time?.toString(),
        draft.endTime?.toString(),
        draft.repeatUnit,
        draft.repeatInterval,
        draft.remindBeforeMinutes,
        draft.keepReminding,
      ),
    )

  /** The draft, or null when there's none or it can't be read. */
  fun read(text: String?): ItemDraft? =
    runCatching {
        json.decodeFromString(Saved.serializer(), text ?: return null).let {
          ItemDraft(
            it.kind,
            it.title,
            it.date?.let(LocalDate::parse),
            it.time?.let(LocalTime::parse),
            it.endTime?.let(LocalTime::parse),
            it.repeatUnit,
            it.repeatInterval,
            it.remindBeforeMinutes,
            it.keepReminding,
          )
        }
      }
      .getOrNull()

  /**
   * [draft]'s own changes since the form opened on [opened], put on the item as it is [now], so what changed elsewhere
   * while the app was closed isn't taken for the user's.
   */
  fun carryOver(draft: ItemDraft, opened: ItemDraft, now: ItemDraft): ItemDraft {
    fun <T> pick(field: (ItemDraft) -> T): T = if (field(draft) != field(opened)) field(draft) else field(now)
    return ItemDraft(
      kind = pick { it.kind },
      title = pick { it.title },
      date = pick { it.date },
      time = pick { it.time },
      endTime = pick { it.endTime },
      repeatUnit = pick { it.repeatUnit },
      repeatInterval = pick { it.repeatInterval },
      remindBeforeMinutes = pick { it.remindBeforeMinutes },
      keepReminding = pick { it.keepReminding },
    )
  }
}
