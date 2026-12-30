package io.github.dl4p1n.waypoint.data.calendar

import android.content.Context
import android.content.SharedPreferences

/**
 * Where the calendar links themselves live, apart from the database: in calendar_links.xml, which backup_rules.xml and
 * data_extraction_rules.xml leave out of Android's backups (docs/design/general-calendar-plan.md 2.8). Each link is kept by
 * its calendar's uid. Nothing here is ever logged. [readLinks] is the "Read calendar links" switch: while it's off,
 * nothing is fetched.
 */
interface LinkStore {
  var readLinks: Boolean

  fun link(calendarUid: String): String?

  fun save(calendarUid: String, link: String)

  fun forget(calendarUid: String)

  /** What Settings adds to the calendar's status after its last read (times that may be off), or null. */
  fun note(calendarUid: String): String?

  fun keepNote(calendarUid: String, note: String?)
}

class CalendarLinkStore(private val prefs: SharedPreferences) : LinkStore {
  override var readLinks: Boolean
    get() = prefs.getBoolean(SWITCH, false)
    set(value) = prefs.edit().putBoolean(SWITCH, value).apply()

  override fun link(calendarUid: String): String? = prefs.getString(KEY + calendarUid, null)

  override fun save(calendarUid: String, link: String) {
    prefs.edit().putString(KEY + calendarUid, link).apply()
  }

  override fun forget(calendarUid: String) {
    prefs.edit().remove(KEY + calendarUid).remove(NOTE + calendarUid).apply()
  }

  override fun note(calendarUid: String): String? = prefs.getString(NOTE + calendarUid, null)

  override fun keepNote(calendarUid: String, note: String?) {
    prefs.edit().putString(NOTE + calendarUid, note).apply()
  }

  companion object {
    const val FILE = "calendar_links"
    private const val SWITCH = "read_calendar_links"
    private const val KEY = "link:"
    private const val NOTE = "note:"

    fun open(context: Context) = CalendarLinkStore(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))
  }
}

/** A store in memory, for tests. */
class MemoryLinkStore(override var readLinks: Boolean = true) : LinkStore {
  val links = linkedMapOf<String, String>()
  private val notes = mutableMapOf<String, String>()

  override fun link(calendarUid: String) = links[calendarUid]

  override fun save(calendarUid: String, link: String) {
    links[calendarUid] = link
  }

  override fun forget(calendarUid: String) {
    links.remove(calendarUid)
    notes.remove(calendarUid)
  }

  override fun note(calendarUid: String) = notes[calendarUid]

  override fun keepNote(calendarUid: String, note: String?) {
    if (note == null) notes.remove(calendarUid) else notes[calendarUid] = note
  }
}
