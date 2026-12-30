package io.github.dl4p1n.waypoint.backup

import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.NeverSent
import kotlin.time.Instant

/** What a backup file says about itself, read before anything is changed. [madeAt] is its made_at text, if it has one. */
sealed interface BackupVerdict {
  data class Ok(val schemaVersion: Int, val madeAt: String?) : BackupVerdict

  data class Problem(val message: String) : BackupVerdict
}

/**
 * The phone's backup file, the same on Android and the iPhone: a plain SQLite copy of the app's database (the shared
 * WaypointDatabase) plus a `backup_info` table that says what it is. See android/docs/backup-format.md. A file made
 * on one phone restores on the other, as long as both are at the same schema version or the restoring one can
 * migrate it.
 */
object BackupFormat {
  const val FORMAT = "waypoint-backup"
  const val FORMAT_VERSION = 1
  const val INFO_TABLE = "backup_info"

  /** Daily copies older than this many days go, but the newest this many always stay. */
  const val KEPT = 14

  /** Copies taken just before a restore are kept apart from the daily ones: all of them for [KEPT] days, and the newest this many after that. */
  const val BEFORE_RESTORE_KEPT = 3

  const val PREFIX = "waypoint-"
  const val EXTENSION = ".db"
  const val BEFORE_RESTORE = "-before-restore"

  /**
   * On the damaged database kept as it was, file for file, when a restore replaces it. It isn't a backup and can't be
   * restored, so it's never listed with the copies.
   */
  const val DAMAGED_COPY = "-damaged"

  /** Tables a copy never holds: SQLite's and Android's own, Room's change log, and the info table, which is written last. */
  val NOT_COPIED: Set<String> = setOf("android_metadata", "room_table_modification_log", INFO_TABLE)

  /**
   * Preference rows that stay on the device they're made on ([NeverSent], sync/schema.json's never_keys): a backup
   * never carries them out, and a restore never puts one in.
   */
  val NEVER_KEPT_UIDS: List<String> = NeverSent.PREFERENCE_KEYS.sorted().map { "pref:$it" }

  /** Removes the never-kept preference rows from a database that has a preferences table. */
  val DROP_NEVER_KEPT_SQL: String = "DELETE FROM `preferences` WHERE uid IN (${NEVER_KEPT_UIDS.joinToString(", ") { "'$it'" }})"

  private const val TOMBSTONES = "tombstones"
  private const val ROOM_MASTER = "room_master_table"

  /** What `backup_info` holds for a copy made now. */
  fun info(madeBy: String, appVersion: String, madeAt: Instant, schemaVersion: Int = WaypointDatabase.VERSION): Map<String, String> =
    linkedMapOf(
      "format" to FORMAT,
      "format_version" to FORMAT_VERSION.toString(),
      "made_by" to madeBy,
      "app_version" to appVersion,
      "schema_version" to schemaVersion.toString(),
      "made_at" to madeAt.toString(),
    )

  /**
   * The tables a restore replaces, in order: sync's bookkeeping (with sync_clock empty, the sync triggers log nothing
   * while the rows go back), the tombstones, then every table that syncs, then the ones kept on the phone only (such
   * as the reminder cards that are up), since those point at the restored rows by their ids. Room's own record of the
   * schema stays as it is.
   */
  fun restoredTables(tables: Collection<String>): List<String> {
    val bookkeeping = Sync.BOOKKEEPING.filter { it in tables }
    val synced = Sync.TABLES.filter { it in tables }
    val phoneOnly = tables.filter { it != TOMBSTONES && it != ROOM_MASTER && it !in Sync.TABLES && it !in Sync.BOOKKEEPING }.sorted()
    return bookkeeping + listOfNotNull(TOMBSTONES.takeIf { it in tables }) + synced + phoneOnly
  }

  /**
   * Whether a file with these [tables], `backup_info` rows and `user_version` can be restored here. [oldest] is the
   * oldest schema version this phone can bring up to date: Android has every migration (1); the iPhone has the shared
   * ones, so it takes files from the version it started with (PhoneBackups.OLDEST).
   */
  fun checkTables(tables: Set<String>, info: Map<String, String>, version: Int, oldest: Int = 1): BackupVerdict {
    // The PC's database has its captures table; the phone's never has.
    if ("captures" in tables) return BackupVerdict.Problem(BackupWords.FROM_THE_PC)
    val ours = info["format"] == FORMAT || ROOM_MASTER in tables
    if (!ours || "items" !in tables || "item_history" !in tables || version < 1) return BackupVerdict.Problem(BackupWords.NOT_A_BACKUP)
    val formatVersion = info["format_version"]?.toIntOrNull() ?: FORMAT_VERSION
    if (version > WaypointDatabase.VERSION || formatVersion > FORMAT_VERSION) return BackupVerdict.Problem(BackupWords.NEWER)
    if (version < oldest) return BackupVerdict.Problem(BackupWords.OLDER)
    return BackupVerdict.Ok(version, info["made_at"])
  }

  /** The table's name from its CREATE TABLE line, as Room writes it: CREATE TABLE `items` (...) or CREATE TABLE IF NOT EXISTS `items`. */
  fun tableName(createSql: String): String =
    Regex("""CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[`"\[]?([^`"\]\s(]+)""", RegexOption.IGNORE_CASE).find(createSql)?.groupValues?.get(1)
      ?: error("Can't read a table name")
}

/** What Backup and Restore say, in the PC's words where it has them. The same on Android and the iPhone. */
object BackupWords {
  const val SECTION = "Backup"
  const val BACK_UP_NOW = "Back up now"
  const val RESTORE = "Restore a backup..."
  const val RESTORE_TITLE = "Restore a backup"
  const val RESTORE_CONFIRM = "Restore"
  const val DAILY = "Keep a daily copy on this phone"
  const val ABOUT =
    "Back up now saves a copy of everything where you pick, such as Downloads or a drive's folder. Waypoint never sends it anywhere itself."
  const val ABOUT_IPHONE =
    "Back up now saves a copy of everything where you pick, such as a folder in Files. Waypoint never sends it anywhere itself. A backup from Waypoint on Android restores here too."
  const val DAILY_NOTE =
    "The newest ${BackupFormat.KEPT} are kept. They go if the app is uninstalled, so use Back up now to keep one somewhere else too."
  const val DAILY_FAILED = "The last daily copy couldn't be made. Waypoint tries again the next time it opens. If this phone is nearly full, free up some space."
  const val COPIES_HEADING = "Copies on this phone"
  const val NO_COPIES = "No copies yet."
  const val SAFETY_NOTE = "A copy of how things are right now is saved on this phone first, so you can switch back."
  const val BACKUP_FAILED = "Backup didn't work. Try Back up now again in a moment."
  const val RESTORE_FAILED = "The restore didn't work, so nothing was changed. Try again, or pick another backup."
  const val DAMAGED = "That backup is damaged, so nothing was changed."
  const val NOT_A_BACKUP = "That file isn't a Waypoint backup, so nothing was changed."
  const val NO_ROOM = "This phone is too full to copy that backup in, so nothing was changed. Free up some space, then try again."
  const val CANT_COPY = "Waypoint couldn't copy that file in to check it, so nothing was changed. Try again, or pick another backup."
  const val FROM_THE_PC = "That's a backup from Waypoint on a PC. The phone can't restore those yet, so nothing was changed."
  const val NEWER = "That backup is from a newer Waypoint. Update the app, then restore it. Nothing was changed."
  const val OLDER = 
    "That backup is from an older Waypoint, which the iPhone can't bring up to date yet. Restore it in Waypoint on Android, then make a new backup there. Nothing was changed."
  const val RESTORED = "Restored. How things were before is saved under Copies on this phone, so you can switch back."

  /**
   * Android, on the bar of the next page shown, once: the app's data was damaged outside a restore, the damaged file
   * was set aside and the app began again empty. A phone that isn't paired gets it back from a backup.
   */
  const val WAS_DAMAGED = "Waypoint's data on this phone was damaged, so Waypoint has started empty. To get it back, use Restore a backup in Settings."

  /** The same on a paired phone, where the next sync brings back what had reached the PC, and a restore isn't needed. */
  const val WAS_DAMAGED_PAIRED = "Waypoint's data on this phone was damaged, so Waypoint has started empty. The next sync with your PC brings back everything that had synced."

  /** After a restore over damaged data, which goes in at the next start (StagedRestore). */
  const val RESTORE_WAITS =
    "Waypoint's data on this phone is damaged, so the restore finishes the next time Waypoint starts. Close Waypoint and open it again. Anything you change before then isn't kept."

  fun backedUp(name: String) = "Backed up. Saved a copy as $name."

  /**
   * Under the question, only while this phone is paired: sync's restore rule (docs/design/sync-design.md 2.9) puts
   * what the backup holds back on the other devices too, and takes nothing off them, so what was added since is gone
   * here only until the PC sends it back. The PC says the same.
   */
  const val OTHER_DEVICES =
    "Changes made since the backup are undone on your other devices too. Anything added since then comes back from them at the next sync."

  /** The question before a restore, as the PC asks it: "Replace everything in Waypoint with the backup from Tuesday, Dec 8 at 9:00 AM?" */
  fun replaceEverything(fromWhen: String?) =
    if (fromWhen == null) "Replace everything in Waypoint with that backup?" else "Replace everything in Waypoint with the backup from $fromWhen?"
}
