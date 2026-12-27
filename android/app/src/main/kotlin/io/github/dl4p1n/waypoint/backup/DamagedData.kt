package io.github.dl4p1n.waypoint.backup

import java.io.File
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime

/**
 * A damaged database kept as it is, and what the app remembers of having begun again empty because of one.
 *
 * Android deletes the app's database the moment SQLite reports damage in it, and the app goes on with a new, empty
 * one. Before that happens the damaged file is kept here, in the backups folder under the name a restore over
 * damaged data gives it ([BackupNames.damagedName]), with the same 14 days. A small note in the no-backup folder then
 * says the app began again empty: until a page has shown it, the user is still to be told, and until a restore goes
 * in, the copies made before the damage aren't cleared out to make room for copies of the empty database.
 *
 * Plain files only, so every rule here is checked without a phone.
 */
object DamagedData {
  /**
   * Copies [live] and its write-ahead log, which holds its newest changes, as they are into [folder], under the next
   * free name for [now]: an earlier one is never written over. Throws when it can't, leaving nothing half made. One
   * at a time, since the damage can be met on several threads at once.
   */
  @Synchronized
  fun keep(folder: File, live: File, now: LocalDateTime): File {
    folder.mkdirs()
    val target = File(folder, BackupNames.damagedName(now.toKotlinLocalDateTime(), folder.list()?.toSet().orEmpty()))
    val partial = File(target.path + ".partial")
    val log = File(target.path + "-wal")
    try {
      live.copyTo(partial, overwrite = true)
      File(live.path + "-wal").takeIf { it.exists() }?.copyTo(log, overwrite = true)
      // The file's own time goes along: it's how the same damage, reported again, is known from new damage.
      partial.setLastModified(live.lastModified())
      check(partial.renameTo(target)) { "Couldn't keep the damaged data" }
    } catch (e: Exception) {
      listOf(partial, log, target).forEach { it.delete() }
      throw e
    }
    return target
  }

  /**
   * [keep], unless this very file is kept already: SQLite reports the same damage on every thread that meets it, and
   * again at the next start if the app was closed before the file went. Returns whether the damaged data is kept.
   */
  @Synchronized
  fun keepOnce(folder: File, live: File, now: LocalDateTime): Boolean {
    if (!live.exists()) return false
    val ending = BackupFormat.DAMAGED_COPY + BackupFormat.EXTENSION
    val kept = folder.listFiles().orEmpty().any { it.name.endsWith(ending) && it.length() == live.length() && it.lastModified() == live.lastModified() }
    return kept || runCatching { keep(folder, live, now) }.isSuccess
  }

  private fun note(place: File) = File(place, "data-was-damaged")

  private fun toldNote(place: File) = File(place, "data-was-damaged.told")

  /** The app began again empty at [at], after damaged data was kept. [place] is the no-backup folder. */
  fun emptied(place: File, at: LocalDateTime) {
    runCatching {
      // The first time stays: copies made since then are of the empty database.
      if (emptiedAt(place) == null) note(place).writeText(at.withNano(0).toString())
      toldNote(place).delete()
    }
  }

  /** When the app began again empty, while no restore has gone in since, or null. */
  fun emptiedAt(place: File): LocalDateTime? = runCatching { LocalDateTime.parse(note(place).readText().trim()) }.getOrNull()

  /** Whether the user is still to be told that the data here was damaged. */
  fun toTell(place: File): Boolean = note(place).exists() && !toldNote(place).exists()

  /** A page has shown it. */
  fun told(place: File) {
    runCatching { toldNote(place).createNewFile() }
  }

  /** A restore went in: there's nothing left to tell, and the copies go by their usual rules again. */
  fun restored(place: File) {
    note(place).delete()
    toldNote(place).delete()
  }

  /**
   * Whether a copy made at [at] may be cleared out by the usual rules. One made before the app began again empty may
   * not, until a restore goes in: it holds what the damage took, and each day's copy of the empty database would
   * otherwise push one of them out.
   */
  fun mayClear(at: LocalDateTime, emptiedAt: LocalDateTime?): Boolean = emptiedAt == null || !at.isBefore(emptiedAt)
}
