package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.core.calendar.EventType

/**
 * Pasted calendar links, and the words Settings uses for them (docs/design/general-calendar-plan.md 2.1 and 5): the
 * Android app's CalendarLinks, in shared code for the iPhone, with no java.net. A link is a secret: anyone with it can
 * read the calendar. So it's only ever shown as its host, and never goes into a log, an error or a message.
 */
object CalendarLinks {
  const val TITLE = "Calendar links"
  const val READ_SWITCH = "Read calendar links"

  const val READ_NOTE =
    "Waypoint can show events from calendar links you paste here, like a Google, Outlook, iCloud or Canvas link. To do " +
      "that it goes on the internet, only to fetch those links, when you open the app and every few hours. It sends " +
      "nothing from your phone except the request for the calendar. Turn this off any time. Waypoint then stops " +
      "fetching and keeps what it has until you delete a link."

  const val HINT = "Paste a calendar link from Google, Outlook, iCloud, Canvas or anywhere else"
  const val NO_LINK = "Paste a calendar link first."
  const val NOT_A_LINK =
    "That doesn't look like a calendar link. Copy the whole link. It starts with https:// or webcal:// and often ends in .ics."
  const val ALREADY_ADDED = "That calendar is already here."
  const val NOT_A_CALENDAR = "That link didn't give back a calendar. Check that it's the whole link."
  const val TOO_MANY = "Keep it to 20 calendars or fewer."
  const val MAX_CALENDARS = 20

  /** A calendar with no link on this phone: its events come from the PC that reads it. */
  const val FROM_PC = "Read by your PC. Its events come with sync."
  const val NOT_READ = "Not read yet."
  const val NAME = "Name"
  const val NO_NAME = "Give the calendar a name."
  const val REFRESH = "Refresh now"
  const val READING = "Reading..."

  fun added(name: String, found: Int) = "Added $name with ${if (found == 1) "1 event" else "$found events"}. Waypoint reads it again every hour."

  fun deleted(name: String) = "Deleted $name and its events."

  fun couldNotRead(reason: String?) = "Couldn't read that link: ${reason ?: "it didn't answer"}. Check it and try again."

  /**
   * Tidies a pasted link, or returns null when it isn't one, as the PC's CalendarFeedSetup.Clean: webcal:// and
   * webcals:// become https://, and only https with a host is taken. Plain http would show the link, and the
   * calendar, to anyone on the network.
   */
  fun clean(text: String?): String? {
    var link = text?.trim().orEmpty()
    for (scheme in listOf("webcal://", "webcals://")) if (link.startsWith(scheme, ignoreCase = true)) link = "https://" + link.substring(scheme.length)
    if (!link.startsWith(HTTPS, ignoreCase = true)) return null
    val rest = link.substring(HTTPS.length)
    if (rest.any { it <= ' ' || it == '\u007F' || it in NEVER }) return null
    if (hostOf(rest).isEmpty()) return null
    return HTTPS + ascii(rest)
  }

  /** The host of a cleaned link, lowercased: "calendar.google.com". */
  fun host(link: String): String = if (link.startsWith(HTTPS, ignoreCase = true)) hostOf(link.substring(HTTPS.length)).lowercase() else ""

  /**
   * Where a redirect's Location leads from [base] (a cleaned https link): another address whole, or one on the same
   * host. Null when it can't be read. The caller still has to check that it's https.
   */
  fun resolve(base: String, location: String): String? {
    val to = location.trim()
    if (to.isEmpty() || to.any { it <= ' ' || it == '\u007F' || it in NEVER }) return null
    if (SCHEME.matchesAt(to, 0)) return ascii(to)
    val rest = base.substring(HTTPS.length)
    val authority = rest.substring(0, authorityEnd(rest))
    val path = rest.substring(authority.length).substringBefore('#')
    val joined =
      when {
        to.startsWith("//") -> return "https:" + ascii(to)
        to.startsWith("/") -> to
        to.startsWith("?") -> path.substringBefore('?').ifEmpty { "/" } + to
        to.startsWith("#") -> path.ifEmpty { "/" }
        else -> path.substringBefore('?').substringBeforeLast('/', "") + "/" + to
      }
    val query = joined.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) joined.length else it }
    return HTTPS + authority + ascii(withoutDots(joined.substring(0, query)) + joined.substring(query))
  }

  /** A path with its "." and ".." steps taken (RFC 3986 5.2.4). */
  private fun withoutDots(path: String): String {
    val out = ArrayList<String>()
    val steps = path.split('/')
    for ((at, step) in steps.withIndex()) {
      when (step) {
        "." -> if (at == steps.lastIndex) out += ""
        ".." -> {
          if (out.size > 1) out.removeAt(out.lastIndex)
          if (at == steps.lastIndex) out += ""
        }
        else -> out += step
      }
    }
    return out.joinToString("/").let { if (it.startsWith("/")) it else "/$it" }
  }

  private fun authorityEnd(rest: String): Int = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }

  /** The host in what follows "https://": without a name and password before it or a port after it. */
  private fun hostOf(rest: String): String {
    val authority = rest.substring(0, authorityEnd(rest)).substringAfterLast('@')
    if (authority.startsWith("[")) return authority.substringBefore(']', "").let { if (it.isEmpty()) "" else "$it]" }
    return authority.substringBefore(':')
  }

  /** Letters outside ASCII as %XX of their UTF-8 bytes, as java.net.URI.toASCIIString writes them. */
  private fun ascii(text: String): String {
    if (text.all { it.code < 128 }) return text
    val out = StringBuilder()
    var at = 0
    while (at < text.length) {
      val c = text[at]
      if (c.code < 128) {
        out.append(c)
        at++
      } else {
        val size = if (c.isHighSurrogate() && at + 1 < text.length) 2 else 1
        for (byte in text.substring(at, at + size).encodeToByteArray()) {
          out.append('%').append(HEX[(byte.toInt() shr 4) and 15]).append(HEX[byte.toInt() and 15])
        }
        at += size
      }
    }
    return out.toString()
  }

  /**
   * A name for a new calendar: the calendar's own X-WR-CALNAME, else one from its host (plan 2.1), else "Calendar".
   */
  fun defaultName(calendarName: String?, host: String): String {
    calendarName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(MAX_NAME) }
    return when {
      host.endsWith("instructure.com") -> "Canvas"
      host.endsWith("google.com") -> "Google Calendar"
      host.contains("outlook") || host.endsWith("office365.com") || host.endsWith("live.com") -> "Outlook"
      host.endsWith("icloud.com") -> "iCloud"
      else -> "Calendar"
    }
  }

  /** A Canvas link starts as Usually: Deadline (plan 2.4). Everything else starts with no Usually. */
  fun usuallyFor(host: String): EventType? = if (host.endsWith("instructure.com")) EventType.Deadline else null

  const val MAX_NAME = 80
  private const val HTTPS = "https://"
  private const val NEVER = "\"<>\\^`{|}"
  private const val HEX = "0123456789ABCDEF"
  private val SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*:")
}
