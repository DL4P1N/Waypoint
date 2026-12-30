package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.sync.engine.TextStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where the calendar links themselves live, apart from the database, so they're in no backup and never sync
 * (docs/design/general-calendar-plan.md 2.8). Each link is kept by its calendar's uid. Nothing here is ever logged.
 * [readLinks] is the "Read calendar links" switch: while it's off, nothing is fetched.
 */
interface LinkStore {
  var readLinks: Boolean

  fun link(calendarUid: String): String?

  fun save(calendarUid: String, link: String)

  fun forget(calendarUid: String)

  /** What Settings adds to the calendar's status after its last read (times that may be off), or null. */
  fun note(calendarUid: String): String?

  fun keepNote(calendarUid: String, note: String?)

  /** The calendars this phone has a link for. */
  fun uids(): Set<String>
}

/**
 * The links in one small file, written whole each time. On the iPhone that's a file kept out of iCloud and computer
 * backups (fileTextStorage), as Android keeps its links in a preferences file its backups leave out. A file with
 * something else in it counts as empty with the switch off, so nothing is fetched by mistake. One that's there but
 * can't be read yet (the iPhone before its first unlock after a restart) is read again the next time it's asked for,
 * and nothing is written over it meanwhile.
 */
class FileLinkStore(private val file: TextStorage) : LinkStore {
  @Serializable private data class Kept(val read: Boolean = false, val links: Map<String, String> = emptyMap(), val notes: Map<String, String> = emptyMap())

  private var loaded: Kept? = null

  private fun kept(): Kept? {
    loaded?.let { return it }
    val text = if (file.exists) file.read() ?: return null else null
    return (text?.let { runCatching { json.decodeFromString(Kept.serializer(), it) }.getOrNull() } ?: Kept()).also { loaded = it }
  }

  private fun keep(change: (Kept) -> Kept) {
    val was = kept() ?: return
    val changed = change(was)
    if (changed == was) return
    loaded = changed
    file.write(json.encodeToString(Kept.serializer(), changed))
  }

  override var readLinks: Boolean
    get() = kept()?.read == true
    set(value) = keep { it.copy(read = value) }

  override fun link(calendarUid: String): String? = kept()?.links?.get(calendarUid)

  override fun save(calendarUid: String, link: String) = keep { it.copy(links = it.links + (calendarUid to link)) }

  override fun forget(calendarUid: String) = keep { it.copy(links = it.links - calendarUid, notes = it.notes - calendarUid) }

  override fun note(calendarUid: String): String? = kept()?.notes?.get(calendarUid)

  override fun keepNote(calendarUid: String, note: String?) = keep { it.copy(notes = if (note == null) it.notes - calendarUid else it.notes + (calendarUid to note)) }

  override fun uids(): Set<String> = kept()?.links?.keys.orEmpty()

  private companion object {
    val json = Json { ignoreUnknownKeys = true }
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

  override fun uids(): Set<String> = links.keys.toSet()
}
