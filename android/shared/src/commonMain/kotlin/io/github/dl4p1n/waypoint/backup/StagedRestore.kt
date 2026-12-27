package io.github.dl4p1n.waypoint.backup

import androidx.sqlite.SQLiteConnection
import io.github.dl4p1n.waypoint.data.WaypointDatabase

/**
 * A restore over damaged data, which takes two steps. Rows can't be put back into a damaged file: clearing its tables
 * reads the damaged parts, and what was damaged would stay in the file. The app holds the file open for as long as it
 * runs, so a whole new one can't take its place then either.
 *
 * So the restore is made ready as a database of its own ([seal]) and left beside the app's under [ENDING], in one
 * rename. The next time the app starts, before it opens its database, [putInPlace] moves it in. Killed at any
 * point, the app has either the data from before or the whole restore, and it always starts.
 */
object StagedRestore {
  /** On the restored database waiting beside the app's own for the next start. */
  const val ENDING = ".restored"

  /** What SQLite keeps beside a database file. Left from another file, a log or a journal would be played into the new one. */
  val BESIDE = listOf("-wal", "-shm", "-journal")

  /**
   * Makes the database in [file] one file on its own, with nothing left in a log beside it, and checks it's whole.
   * Throws when it isn't.
   */
  fun seal(file: String, open: (String) -> SQLiteConnection) {
    val c = open(file)
    try {
      c.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { it.step() }
      val mode = c.prepare("PRAGMA journal_mode = DELETE").use { if (it.step()) it.getText(0) else null }
      check(mode.equals("delete", ignoreCase = true)) { "The restored data is still in its log" }
      check(whole(c)) { "The restored data didn't come out whole" }
    } finally {
      c.close()
    }
  }

  /**
   * Before the app opens its database at [live]: moves a restore that's waiting into its place, and says whether it
   * did. One that isn't whole (the phone lost power while it was written, say) is dropped, so the data from before
   * stays. Run again after being cut short at any point, it carries on from there.
   */
  fun putInPlace(disk: BackupDisk, live: String, open: (String) -> SQLiteConnection): Boolean {
    val waiting = live + ENDING
    // Left by a restore cut short before it was ready.
    disk.delete("$waiting.partial")
    if (!disk.exists(waiting)) return false
    val whole = runCatching { open(waiting).let { c -> try { whole(c) } finally { c.close() } } }.getOrDefault(false)
    if (!whole) {
      for (suffix in listOf("") + BESIDE) disk.delete(waiting + suffix)
      return false
    }
    for (suffix in BESIDE) disk.delete(waiting + suffix)
    // The old file's log and journal go first: left behind, SQLite would play them into the restored file.
    for (suffix in BESIDE) disk.delete(live + suffix)
    if (BESIDE.any { disk.exists(live + it) }) return false
    disk.move(waiting, live)
    return true
  }

  /**
   * A whole database the app can open. One made by the app before an update is still taken: the app brings it up to
   * date when it opens it, as it would its own.
   */
  private fun whole(c: SQLiteConnection): Boolean {
    val integrity = c.prepare("PRAGMA integrity_check").use { if (it.step()) it.getText(0) else null }
    val version = c.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else 0 }
    return integrity == "ok" && version in 1..WaypointDatabase.VERSION
  }
}
