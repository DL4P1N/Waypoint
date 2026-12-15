package io.github.dl4p1n.waypoint.find

import kotlinx.datetime.LocalDateTime

/**
 * One searchable thing, the PC's SearchDoc. [text] is how it reads, [detail] a line about it, and [raw] any longer
 * original text that's matched against but not shown. [key] is whatever the caller needs to find it again.
 */
data class SearchDoc<T>(val key: T, val text: String, val at: LocalDateTime?, val detail: String? = null, val raw: String? = null)

/**
 * Plain local matching, ported from the PC's SearchIndex, so nothing stored has to go anywhere to be found. The
 * Android app's core.find.SearchIndex on kotlinx-datetime.
 */
object SearchIndex {
  private const val MIN_WORD_LENGTH = 3

  private val ignored =
    setOf(
      "the", "and", "for", "that", "this", "with", "was", "are", "did", "what", "when", "where", "which", "who", "how",
      "about", "from", "have", "had", "has", "need", "needed", "write", "wrote", "find", "show", "look", "undo",
      "again", "back", "reopen", "not", "you", "your", "his", "her", "their", "can", "could", "should", "would", "want", "all",
    )

  private val trimmed = charArrayOf('.', ',', '!', '?', ':', ';', '"', '\'', '(', ')')

  private val spaces = Regex("\\s+")

  /** The words worth matching on. A plural matches its singular, since matching is by substring. */
  fun words(text: String?): List<String> {
    val seen = LinkedHashMap<String, String>()
    (text ?: "")
      .split(spaces)
      .filter { it.isNotEmpty() }
      .map { it.trim(*trimmed) }
      .filter { it.length >= MIN_WORD_LENGTH && it.lowercase() !in ignored }
      .map { if (it.length > MIN_WORD_LENGTH && it.endsWith('s')) it.dropLast(1) else it }
      .forEach { if (it.lowercase() !in seen) seen[it.lowercase()] = it }
    return seen.values.toList()
  }

  /** Whether any word of [note] appears in [text]. */
  fun mentions(text: String, note: String): Boolean = words(note).any { text.contains(it, ignoreCase = true) }

  /** The docs that match, best first, then newest (undated last). Without words, everything matches. */
  fun <T> find(docs: List<SearchDoc<T>>, query: String?): List<SearchDoc<T>> {
    val words = words(query)
    return docs
      .map { doc -> doc to words.count { haystack(doc).contains(it, ignoreCase = true) } }
      .filter { (_, score) -> words.isEmpty() || score > 0 }
      .sortedWith(compareByDescending<Pair<SearchDoc<T>, Int>> { it.second }.thenByDescending { it.first.at })
      .map { it.first }
  }

  private fun haystack(doc: SearchDoc<*>): String = listOfNotNull(doc.text, doc.detail, doc.raw).joinToString(" ")
}
