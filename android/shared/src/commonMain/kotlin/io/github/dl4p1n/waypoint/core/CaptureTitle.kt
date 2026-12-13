package io.github.dl4p1n.waypoint.core

/**
 * A title for an item made from a long capture: its first sentence, kept to about [MAX_LENGTH] characters and cut
 * between words. The whole text is kept as the item's body, so nothing typed is lost. Ported from the PC's
 * CaptureTitle.
 */
object CaptureTitle {
  const val MAX_LENGTH = 120

  private const val ELLIPSIS = "…"

  /** A stop this early is more likely "Dr." or "Ch." than the end of a sentence. */
  private const val SHORTEST_SENTENCE = 12

  private val sentenceEnd = Regex("""[.!?](?=\s)""")
  private val spaces = Regex("""\s+""")

  /**
   * The title to show, and the full text when the title is shorter than it, or null when the text is already a
   * title: one line of at most [MAX_LENGTH] characters.
   */
  fun shorten(text: String): Pair<String, String?> {
    val full = text.trim()
    if (full.length <= MAX_LENGTH && !full.contains('\n')) {
      return full to null
    }

    val flat = spaces.replace(full, " ")
    val end = sentenceEnd.findAll(flat).firstOrNull { it.range.first + 1 >= SHORTEST_SENTENCE }
    var sentence = if (end == null) flat else flat.substring(0, end.range.first + 1)
    val firstLine = full.split('\n', limit = 2)[0].trim()
    if (firstLine.isNotEmpty() && firstLine.length < sentence.length) {
      sentence = spaces.replace(firstLine, " ")
    }

    if (sentence.length > MAX_LENGTH) {
      val cut = sentence.lastIndexOf(' ', MAX_LENGTH - ELLIPSIS.length)
      val kept = if (cut > 0) sentence.substring(0, cut) else sentence.substring(0, MAX_LENGTH - ELLIPSIS.length)
      sentence = kept.trimEnd(',', ';', ':', ' ', '-') + ELLIPSIS
    }

    return sentence to full
  }
}
