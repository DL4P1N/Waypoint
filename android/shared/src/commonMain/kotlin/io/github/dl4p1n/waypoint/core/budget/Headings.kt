package io.github.dl4p1n.waypoint.core.budget

/**
 * Section headings show in sentence case, as the PC's Headings. Report sections keep their capitals as names the
 * code matches on, so they're turned into words only where they're shown.
 */
object Headings {
  private val names: Set<String> =
    listOf(
      "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
      "Jan", "Feb", "Mar", "Apr", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
      "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday",
      "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat",
    ).map { it.lowercase() }.toSet()

  /** "SPENT IN OCTOBER SO FAR" becomes "Spent in October so far". Month and day names keep their capital. */
  fun sentence(heading: String?): String {
    if (heading.isNullOrBlank() || heading.any { it.isLowerCase() }) return heading.orEmpty()
    return heading.lowercase().split(' ').mapIndexed { index, word ->
      val bare = word.trimEnd(',', '.', ':')
      if (index == 0 || bare in names) word.replaceFirstChar { it.uppercaseChar() } else word
    }.joinToString(" ")
  }
}
