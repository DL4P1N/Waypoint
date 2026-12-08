package io.github.dl4p1n.waypoint.backup

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * One copy of the database kept on the phone, named as the PC names its own: "waypoint-2026-12-08-140509.db", with
 * "-before-restore" on the copy taken just before a restore.
 */
data class BackupCopy(val name: String, val at: LocalDateTime, val beforeRestore: Boolean)

/** The rules for the copies kept on the phone, ported from the PC's WaypointDatabase.Backups.cs. */
object BackupFiles {
  /** Daily copies older than this many days go, but the newest this many always stay. */
  const val KEPT = 14

  /** Copies taken just before a restore are kept apart from the daily ones, the newest this many. */
  const val BEFORE_RESTORE_KEPT = 3

  const val PREFIX = "waypoint-"
  const val EXTENSION = ".db"
  const val BEFORE_RESTORE = "-before-restore"

  private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.US)
  private val label = DateTimeFormatter.ofPattern("EEEE, MMM d 'at' h:mm a", Locale.US)

  /** The file name for a copy made at [at] (the phone's local time). */
  fun name(at: LocalDateTime, beforeRestore: Boolean = false): String =
    PREFIX + stamp.format(at) + (if (beforeRestore) BEFORE_RESTORE else "") + EXTENSION

  /** A name that isn't taken yet: two copies in the same second get the next free second, so every name reads as a time. */
  fun freeName(at: LocalDateTime, beforeRestore: Boolean, taken: Set<String>): String {
    var time = at.withNano(0)
    while (name(time, beforeRestore) in taken) time = time.plusSeconds(1)
    return name(time, beforeRestore)
  }

  /** Reads a copy's name back, or null for any other file (a partial copy, say). */
  fun parse(fileName: String): BackupCopy? {
    if (!fileName.startsWith(PREFIX) || !fileName.endsWith(EXTENSION)) return null
    var middle = fileName.removePrefix(PREFIX).removeSuffix(EXTENSION)
    val beforeRestore = middle.endsWith(BEFORE_RESTORE)
    if (beforeRestore) middle = middle.removeSuffix(BEFORE_RESTORE)
    return try {
      BackupCopy(fileName, LocalDateTime.parse(middle, stamp), beforeRestore)
    } catch (_: DateTimeParseException) {
      null
    }
  }

  /** The copies among [fileNames], newest first. */
  fun copies(fileNames: Iterable<String>): List<BackupCopy> =
    fileNames.mapNotNull(::parse).sortedWith(compareByDescending<BackupCopy> { it.at }.thenBy { it.beforeRestore })

  /** True when today has no daily copy yet. A copy from before a restore doesn't count as that day's. */
  fun isDue(copies: List<BackupCopy>, now: LocalDateTime): Boolean =
    copies.none { !it.beforeRestore && it.at.toLocalDate() == now.toLocalDate() }

  /**
   * The copies to remove: daily ones past the newest [KEPT] that are also [KEPT] days old or more, and copies from
   * before a restore past the newest [BEFORE_RESTORE_KEPT]. [keep] is never removed, such as the one just restored.
   */
  fun toRemove(copies: List<BackupCopy>, now: LocalDateTime, keep: String? = null): List<BackupCopy> {
    val sorted = copies.sortedByDescending { it.at }
    val cutoff = now.toLocalDate().minusDays(KEPT.toLong())
    val oldDaily = sorted.filter { !it.beforeRestore }.drop(KEPT).filter { !it.at.toLocalDate().isAfter(cutoff) }
    val oldBefore = sorted.filter { it.beforeRestore }.drop(BEFORE_RESTORE_KEPT)
    return (oldDaily + oldBefore).filter { it.name != keep }
  }

  /** How a copy is shown: "Tuesday, Dec 8 at 9:00 AM", and "(before a restore)" after one taken just before a restore. */
  fun label(copy: BackupCopy): String = label(copy.at) + if (copy.beforeRestore) " (before a restore)" else ""

  fun label(at: LocalDateTime): String = label.format(at)
}

/** What Backup and Restore say, in the PC's words where it has them. */
object BackupWords {
  const val SECTION = "Backup"
  const val BACK_UP_NOW = "Back up now"
  const val RESTORE = "Restore a backup..."
  const val RESTORE_TITLE = "Restore a backup"
  const val RESTORE_CONFIRM = "Restore"
  const val DAILY = "Keep a daily copy on this phone"
  const val ABOUT =
    "Back up now saves a copy of everything where you pick, such as Downloads or a drive's folder. Waypoint never sends it anywhere itself."
  const val DAILY_NOTE =
    "The newest ${BackupFiles.KEPT} are kept. They go if the app is uninstalled, so use Back up now to keep one somewhere else too."
  const val COPIES_HEADING = "Copies on this phone"
  const val NO_COPIES = "No copies yet."
  const val SAFETY_NOTE = "A copy of how things are right now is saved on this phone first, so you can switch back."
  const val BACKUP_FAILED = "Backup didn't work. Try Back up now again in a moment."
  const val RESTORE_FAILED = "The restore didn't work, so nothing was changed. Try again, or pick another backup."
  const val DAMAGED = "That backup is damaged, so nothing was changed."
  const val NOT_A_BACKUP = "That file isn't a Waypoint backup, so nothing was changed."
  const val FROM_THE_PC = "That's a backup from Waypoint on a PC. The phone can't restore those yet, so nothing was changed."
  const val NEWER = "That backup is from a newer Waypoint. Update the app, then restore it. Nothing was changed."
  const val RESTORED = "Restored. How things were before is saved under Copies on this phone, so you can switch back."

  fun backedUp(name: String) = "Backed up. Saved a copy as $name."

  /** The question before a restore, as the PC asks it: "Replace everything in Waypoint with the backup from Tuesday, Dec 8 at 9:00 AM?" */
  fun replaceEverything(fromWhen: String?) =
    if (fromWhen == null) "Replace everything in Waypoint with that backup?" else "Replace everything in Waypoint with the backup from $fromWhen?"
}
