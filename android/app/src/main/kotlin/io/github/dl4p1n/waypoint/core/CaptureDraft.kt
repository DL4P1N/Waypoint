package io.github.dl4p1n.waypoint.core

/**
 * Text handed to To do's capture box from outside the app: something shared to Waypoint, or the Quick Settings tile,
 * which opens the box empty. The box is the same one as on To do, so the line is read by the same QuickCapture.
 */
object CaptureDraft {
  /** What the share sheet and the tile are called. */
  const val LABEL = "Add to To do"

  /** The longest shared text the box takes. A long capture keeps its whole text as the item's body. */
  const val MAX_LENGTH = 2_000

  /**
   * What goes in the box for something shared: its text, with the subject first when it adds something, such as a
   * page's title before its link. Null when nothing usable was shared.
   */
  fun fromShare(text: CharSequence?, subject: CharSequence?): String? {
    val body = text?.toString()?.trim().orEmpty()
    val title = subject?.toString()?.trim().orEmpty()
    val joined =
      when {
        body.isEmpty() -> title
        title.isEmpty() || body.contains(title, ignoreCase = true) -> body
        else -> "$title $body"
      }
    return joined.take(MAX_LENGTH).trim().ifEmpty { null }
  }

  /** The box's text once a draft comes in: the draft alone, or after anything already typed. */
  fun merged(typed: String, draft: String): String =
    when {
      draft.isEmpty() -> typed
      typed.isBlank() -> draft
      else -> "${typed.trimEnd()} $draft"
    }
}
