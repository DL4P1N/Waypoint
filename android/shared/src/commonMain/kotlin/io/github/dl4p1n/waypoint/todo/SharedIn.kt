package io.github.dl4p1n.waypoint.todo

/**
 * Text or a link shared to Waypoint from another app on the iPhone. The share extension can't open the database, so
 * it leaves each as a small text file in the app group's [FOLDER] (android/iosApp/WaypointShare), and the app adds
 * them to To do as plain tasks when it next opens: the words as they are, with no date read out of them.
 */
object SharedIn {
  const val FOLDER = "shared-in"

  /** A title's most characters. A longer one is cut, with … at the end. */
  const val MAX_TITLE = 500

  /** The files to take in, oldest first (their names start with when they were shared). Any other file is left. */
  fun order(names: List<String>): List<String> = names.filter { it.endsWith(".txt") }.sorted()

  /** The task's title for what was shared: on one line, or null when there's nothing to add. */
  fun title(text: String?): String? {
    val line = text?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.joinToString(" ").orEmpty()
    return when {
      line.isEmpty() -> null
      line.length > MAX_TITLE -> line.take(MAX_TITLE - 1).trimEnd() + "…"
      else -> line
    }
  }

  fun added(count: Int): String = if (count == 1) "Added to To do from sharing." else "Added $count to To do from sharing."
}
