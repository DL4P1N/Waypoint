package io.github.dl4p1n.waypoint.backup

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.seconds

/** One copy of the database kept on the phone, as [BackupNames] names it. */
data class SavedCopy(val name: String, val at: LocalDateTime, val beforeRestore: Boolean)

/**
 * The rules for the copies kept on the phone, the PC's (WaypointDatabase.Backups.cs) as Android's BackupFiles has
 * them, on kotlinx-datetime for the iPhone: "waypoint-2026-12-08-140509.db", with "-before-restore" on the copy taken
 * just before a restore.
 */
object BackupNames {
  /** The file name for a copy made at [at] (the phone's local time). */
  fun name(at: LocalDateTime, beforeRestore: Boolean = false): String {
    val stamp = "${at.year.pad(4)}-${at.month.number.pad(2)}-${at.day.pad(2)}-${at.hour.pad(2)}${at.minute.pad(2)}${at.second.pad(2)}"
    return BackupFormat.PREFIX + stamp + (if (beforeRestore) BackupFormat.BEFORE_RESTORE else "") + BackupFormat.EXTENSION
  }

  /** A name that isn't taken yet: two copies in the same second get the next free second, so every name reads as a time. */
  fun freeName(at: LocalDateTime, beforeRestore: Boolean, taken: Set<String>): String {
    var time = LocalDateTime(at.date, LocalTime(at.hour, at.minute, at.second))
    while (name(time, beforeRestore) in taken) time = (time.toInstant(TimeZone.UTC) + 1.seconds).toLocalDateTime(TimeZone.UTC)
    return name(time, beforeRestore)
  }

  /** Reads a copy's name back, or null for any other file (a partial copy, say). */
  fun parse(fileName: String): SavedCopy? {
    if (!fileName.startsWith(BackupFormat.PREFIX) || !fileName.endsWith(BackupFormat.EXTENSION)) return null
    var middle = fileName.removePrefix(BackupFormat.PREFIX).removeSuffix(BackupFormat.EXTENSION)
    val beforeRestore = middle.endsWith(BackupFormat.BEFORE_RESTORE)
    if (beforeRestore) middle = middle.removeSuffix(BackupFormat.BEFORE_RESTORE)
    val m = Regex("""(\d{4})-(\d{2})-(\d{2})-(\d{2})(\d{2})(\d{2})""").matchEntire(middle) ?: return null
    val n = m.groupValues.drop(1).map { it.toInt() }
    return runCatching { SavedCopy(fileName, LocalDateTime(n[0], n[1], n[2], n[3], n[4], n[5]), beforeRestore) }.getOrNull()
  }

  /** The copies among [fileNames], newest first. */
  fun copies(fileNames: Iterable<String>): List<SavedCopy> =
    fileNames.mapNotNull(::parse).sortedWith(compareByDescending<SavedCopy> { it.at }.thenBy { it.beforeRestore })

  /** True when today has no daily copy yet. A copy from before a restore doesn't count as that day's. */
  fun isDue(copies: List<SavedCopy>, now: LocalDateTime): Boolean = copies.none { !it.beforeRestore && it.at.date == now.date }

  /**
   * The copies to remove: daily ones past the newest [BackupFormat.KEPT], and copies from before a restore past the
   * newest [BackupFormat.BEFORE_RESTORE_KEPT], once they are [BackupFormat.KEPT] days old or more. Both go only by
   * age, as on the PC: looking through several backups in a row leaves a before-restore copy each time, and the
   * first of them is the only one holding how things really were. [keep] is never removed.
   */
  fun toRemove(copies: List<SavedCopy>, now: LocalDateTime, keep: String? = null): List<SavedCopy> {
    val sorted = copies.sortedByDescending { it.at }
    val cutoff: LocalDate = now.date.minus(DatePeriod(days = BackupFormat.KEPT))
    val oldDaily = sorted.filter { !it.beforeRestore }.drop(BackupFormat.KEPT)
    val oldBefore = sorted.filter { it.beforeRestore }.drop(BackupFormat.BEFORE_RESTORE_KEPT)
    return (oldDaily + oldBefore).filter { it.at.date <= cutoff && it.name != keep }
  }

  /** How a copy is shown: "Tuesday, Dec 8 at 9:00 AM", and "(before a restore)" after one taken just before a restore. */
  fun label(copy: SavedCopy): String = label(copy.at) + if (copy.beforeRestore) " (before a restore)" else ""

  fun label(at: LocalDateTime): String {
    val day = at.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
    val month = at.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
    val hour = (at.hour % 12).let { if (it == 0) 12 else it }
    return "$day, $month ${at.day} at $hour:${at.minute.pad(2)} ${if (at.hour < 12) "AM" else "PM"}"
  }

  private fun Int.pad(width: Int) = toString().padStart(width, '0')
}
