package io.github.dl4p1n.waypoint.core.notes

/**
 * What a save from the open note writes: its [title] and [body], and whether the note as it was stored is first kept
 * as a note of its own ([copy]), with [NoteSaving.ELSEWHERE] after its title.
 */
data class NoteSave(val title: String, val body: String, val copy: Boolean)

/**
 * How the open note saves, so a change that came in meanwhile, such as the PC's through sync, is never lost under it.
 * The PC's NoteSaving.SaveKeepingOther, for the phones.
 */
object NoteSaving {
  /** After the title of a version kept as its own note, as on the PC. */
  const val ELSEWHERE = " (edited elsewhere)"

  /**
   * What to write over a note that holds [storedTitle] and [storedBody], when the editor loaded or last saved
   * [loadedTitle] and [loadedBody] and now holds [title] and [body]. The title and the text are taken one by one: one
   * changed only elsewhere stays as it's stored, one changed only here is saved, and when the same one changed in both
   * places to something else, the stored note is kept as a copy and what's here is saved. A stored title that only
   * follows a first line that changed elsewhere didn't change on its own.
   */
  fun settle(title: String, body: String, loadedTitle: String, loadedBody: String, storedTitle: String, storedBody: String): NoteSave {
    val bodyElsewhere = storedBody != loadedBody
    val bodyHere = body != loadedBody
    val titleElsewhere = storedTitle != NoteListing.title(loadedTitle, loadedBody) && storedTitle != NoteListing.title(loadedTitle, storedBody)
    val titleHere = title != loadedTitle
    val both =
      bodyElsewhere && bodyHere && storedBody != body ||
        titleElsewhere && titleHere && storedTitle != NoteListing.title(title, body)
    return NoteSave(
      title = if (titleElsewhere && !titleHere) storedTitle else title,
      body = if (bodyElsewhere && !bodyHere) storedBody else body,
      copy = both,
    )
  }
}
