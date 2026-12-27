package io.github.dl4p1n.waypoint.backup

import android.content.Context
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Android's side of the shared [StagedRestore]: a restore over damaged data is made ready as a database of its own
 * and waits in the no-backup folder, and the next time the app starts it's moved into place before the database is
 * opened. Killed at any point, the app has either the data from before or the whole restore.
 */
object WaitingRestore {
  /** Where the restore for the database in [live] waits. The no-backup folder, so Android's own backup never takes it. */
  fun file(context: Context, live: File): File = File(context.noBackupFilesDir, live.name + StagedRestore.ENDING)

  /**
   * Before the app opens its database: moves a waiting restore into its place, and says whether it did. Never
   * throws: a start goes on with the data it has.
   */
  fun putInPlace(context: Context, name: String = WaypointDatabase.FILE_NAME): Boolean =
    runCatching {
        val live = context.getDatabasePath(name)
        putInPlace(file(context, live), live, DatabaseCopy::whole)
      }
      .getOrDefault(false)

  /**
   * The moves themselves. One that isn't [whole] (the phone lost power while it was written, say) is dropped, so the
   * data from before stays. The old file's log and journal go first: left behind, SQLite would play them into the
   * restored file. The last step is one rename, which takes the old file's place in one go.
   */
  internal fun putInPlace(waiting: File, live: File, whole: (File) -> Boolean): Boolean {
    File(waiting.path + ".partial").delete()
    if (!waiting.exists()) return false
    if (!whole(waiting)) {
      for (suffix in listOf("") + StagedRestore.BESIDE) File(waiting.path + suffix).delete()
      return false
    }
    for (suffix in StagedRestore.BESIDE) File(waiting.path + suffix).delete()
    val beside = StagedRestore.BESIDE.map { File(live.path + it) }
    beside.forEach { it.delete() }
    if (beside.any { it.exists() }) return false
    live.parentFile?.mkdirs()
    Files.move(waiting.toPath(), live.toPath(), StandardCopyOption.ATOMIC_MOVE)
    return true
  }
}
