package io.github.dl4p1n.waypoint.core.calendar

import java.net.URI

/**
 * Pasted calendar links, and the words Settings uses for them (docs/design/general-calendar-plan.md 2.1 and 5). A link is a
 * secret: anyone with it can read the calendar. So it's only ever shown as its host, and never goes into a log, an
 * error or a message.
 */
object CalendarLinks {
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

  fun added(name: String) = "Added $name. Reading it now, then every hour."

  fun deleted(name: String) = "Deleted $name and its events."

  /**
   * Tidies a pasted link, or returns null when it isn't one, as the PC's CalendarFeedSetup.Clean: webcal:// and
   * webcals:// become https://, and only https with a host is taken. Plain http would show the link, and the
   * calendar, to anyone on the network.
   */
  fun clean(text: String?): String? {
    var link = text?.trim().orEmpty()
    for (scheme in listOf("webcal://", "webcals://")) if (link.startsWith(scheme, ignoreCase = true)) link = "https://" + link.substring(scheme.length)
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty()) return null
    return uri.toASCIIString()
  }

  /** The host of a cleaned link, lowercased: "calendar.google.com". */
  fun host(link: String): String = runCatching { URI(link).host?.lowercase() }.getOrNull().orEmpty()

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
}
