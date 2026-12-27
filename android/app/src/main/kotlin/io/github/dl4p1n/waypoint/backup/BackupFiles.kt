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

/**
 * The rules for the copies kept on the phone, ported from the PC's WaypointDatabase.Backups.cs. The iPhone has the same
 * rules on kotlinx-datetime (shared BackupNames); the words are shared BackupWords.
 */
object BackupFiles {
  /** Daily copies older than this many days go, but the newest this many always stay. */
  const val KEPT = BackupFormat.KEPT

  /** Copies taken just before a restore are kept apart from the daily ones: all of them for [KEPT] days, and the newest this many after that. */
  const val BEFORE_RESTORE_KEPT = BackupFormat.BEFORE_RESTORE_KEPT

  const val PREFIX = BackupFormat.PREFIX
  const val EXTENSION = BackupFormat.EXTENSION
  const val BEFORE_RESTORE = BackupFormat.BEFORE_RESTORE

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
   * The copies to remove: daily ones past the newest [KEPT], and copies from before a restore past the newest
   * [BEFORE_RESTORE_KEPT], once they are [KEPT] days old or more. Both go only by age, as on the PC: looking through
   * several backups in a row leaves a before-restore copy each time, and the first of them is the only one holding
   * how things really were. [keep] is never removed, such as the one just restored.
   */
  fun toRemove(copies: List<BackupCopy>, now: LocalDateTime, keep: String? = null): List<BackupCopy> {
    val sorted = copies.sortedByDescending { it.at }
    val cutoff = now.toLocalDate().minusDays(KEPT.toLong())
    val oldDaily = sorted.filter { !it.beforeRestore }.drop(KEPT)
    val oldBefore = sorted.filter { it.beforeRestore }.drop(BEFORE_RESTORE_KEPT)
    return (oldDaily + oldBefore).filter { !it.at.toLocalDate().isAfter(cutoff) && it.name != keep }
  }

  /** How a copy is shown: "Tuesday, Dec 8 at 9:00 AM", and "(before a restore)" after one taken just before a restore. */
  fun label(copy: BackupCopy): String = label(copy.at) + if (copy.beforeRestore) " (before a restore)" else ""

  fun label(at: LocalDateTime): String = label.format(at)
}
