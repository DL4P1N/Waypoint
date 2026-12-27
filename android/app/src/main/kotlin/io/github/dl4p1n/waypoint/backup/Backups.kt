package io.github.dl4p1n.waypoint.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.Room
import io.github.dl4p1n.waypoint.data.Migrations
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A backup that was checked and is waiting for the person to say Restore. [fromWhen] is for the question. */
class PendingRestore internal constructor(internal val file: File, val fromWhen: String?, internal val keep: String? = null)

/** What came of choosing a backup: ready to ask about, or a plain reason it can't be used. */
sealed interface Prepared {
  data class Ready(val pending: PendingRestore) : Prepared

  data class Problem(val message: String) : Prepared
}

/**
 * Back up now, Restore a backup, and the daily copies kept on the phone, as on the PC. Nothing goes online: Back up
 * now writes where the person picks with Android's own file picker, and the daily copies stay in the app's own
 * storage. Every change waits its turn, so a daily copy never runs into a restore.
 */
class Backups(
  private val context: Context,
  private val db: WaypointDatabase,
  private val clock: Now,
  val folder: File = File(context.filesDir, "backups"),
  private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE),
  private val instant: () -> Instant = Instant::now,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
  /** Runs after a restore, so the alarms follow the restored reminders. */
  var afterRestore: suspend () -> Unit = {},
  /** sync/schema.json, for the sync restore rule; null leaves sync's tables as the backup has them. */
  private val syncSchema: () -> SyncSchema? = { null },
  /** The id this phone is paired under, or null when it isn't paired, which decides how a restore is stamped. */
  private val syncDevice: () -> String? = { null },
) {
  private val lock = Mutex()
  private val listed = MutableStateFlow(list())
  private val dailyOn = MutableStateFlow(prefs.getBoolean(DAILY_KEY, true))

  /** The copies on the phone, newest first. */
  val copies: StateFlow<List<BackupCopy>> = listed.asStateFlow()

  /** Whether a copy is made each day the app runs. On by default, as on the PC. */
  val daily: StateFlow<Boolean> = dailyOn.asStateFlow()

  fun setDaily(on: Boolean) {
    prefs.edit().putBoolean(DAILY_KEY, on).apply()
    dailyOn.value = on
  }

  /** The name Back up now suggests in the file picker. */
  fun suggestedName(): String = BackupFiles.name(clock.now())

  /** Back up now: writes a copy to [uri], which the person picked. Returns the file's name, to say where it went. */
  suspend fun backUpTo(uri: Uri): String =
    work {
      val temp = File(context.cacheDir, "backup-out.db")
      try {
        DatabaseCopy.write(db, temp, instant(), appVersion())
        val out = openForWriting(uri)
        out.use { stream -> temp.inputStream().use { it.copyTo(stream) } }
      } finally {
        DatabaseCopy.deleteWithJournal(temp)
      }
      displayName(uri) ?: suggestedName()
    }

  /** The daily copy, once a day while it's on. Never throws: a copy that can't be made now is tried next time. */
  suspend fun backUpIfDue(): Boolean =
    runCatching {
        work {
          if (!dailyOn.value || !BackupFiles.isDue(listed.value, clock.now())) return@work false
          saveCopy(beforeRestore = false)
          prune()
          true
        }
      }
      .getOrDefault(false)

  /** Reads a picked file into the app's own storage and checks it, without changing anything. */
  suspend fun prepare(uri: Uri): Prepared =
    work {
      val temp = pickedFile()
      readable(temp) {
        val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Nothing to read")
        input.use { stream -> temp.outputStream().use { stream.copyTo(it) } }
        checked(temp, keep = null) { madeAt -> madeAt?.let { BackupFiles.label(it.atZone(zone()).toLocalDateTime()) } }
      }
    }

  /** The same for one of the copies on the phone. That copy is never cleared out by the restore that uses it. */
  suspend fun prepare(copy: BackupCopy): Prepared =
    work {
      val temp = pickedFile()
      readable(temp) {
        File(folder, copy.name).copyTo(temp, overwrite = true)
        checked(temp, keep = copy.name) { BackupFiles.label(copy.at) }
      }
    }

  /** A file that can't be read at all, gone or cut short, is turned down the same way as one that isn't a backup. */
  private inline fun readable(temp: File, read: () -> Prepared): Prepared =
    try {
      read()
    } catch (_: Exception) {
      DatabaseCopy.deleteWithJournal(temp)
      Prepared.Problem(BackupWords.NOT_A_BACKUP)
    }

  /** Lets go of a backup that won't be restored after all. */
  fun discard(pending: PendingRestore) = DatabaseCopy.deleteWithJournal(pending.file)

  /**
   * Replaces everything with the backup. How things are right now is saved first as a copy on the phone, so the
   * restore can be undone. An older backup is brought up to date the way the app's own database would be. Returns
   * what to say.
   *
   * Before anything is touched, the file is moved out of the cache folder and checked once more. Android may have
   * cleared it away while the question was up, and Room makes a new, empty database for a file that isn't there, which
   * must never replace everything.
   */
  suspend fun restore(pending: PendingRestore): String =
    work {
      val file = File(context.noBackupFilesDir, "restoring.db").also(DatabaseCopy::deleteWithJournal)
      try {
        if (!pending.file.renameTo(file) || DatabaseCopy.check(file) !is BackupCheck.Ok) return@work BackupWords.RESTORE_FAILED
        saveCopy(beforeRestore = true)
        val backup =
          Room.databaseBuilder(context, WaypointDatabase::class.java, file.absolutePath).addMigrations(*Migrations.ALL).build()
        try {
          DatabaseCopy.replace(db, backup.openHelper.writableDatabase, syncSchema(), instant().toEpochMilli(), syncDevice())
        } finally {
          backup.close()
        }
        prune(keep = pending.keep)
        BackupWords.RESTORED
      } catch (_: Exception) {
        BackupWords.RESTORE_FAILED
      } finally {
        DatabaseCopy.deleteWithJournal(pending.file)
        DatabaseCopy.deleteWithJournal(file)
        refresh()
      }
    }
      .also { if (it == BackupWords.RESTORED) afterRestore() }

  private fun checked(temp: File, keep: String?, fromWhen: (Instant?) -> String?): Prepared =
    when (val check = DatabaseCopy.check(temp)) {
      is BackupCheck.Ok -> Prepared.Ready(PendingRestore(temp, fromWhen(check.madeAt), keep))
      is BackupCheck.Problem -> {
        DatabaseCopy.deleteWithJournal(temp)
        Prepared.Problem(check.message)
      }
    }

  /** One file at a time waits to be restored, so choosing again replaces the last one. */
  private fun pickedFile(): File = File(context.cacheDir, "restore-pick.db").also(DatabaseCopy::deleteWithJournal)

  private suspend fun saveCopy(beforeRestore: Boolean): BackupCopy {
    folder.mkdirs()
    val taken = folder.list()?.toSet().orEmpty()
    val name = BackupFiles.freeName(clock.now(), beforeRestore, taken)
    DatabaseCopy.write(db, File(folder, name), instant(), appVersion())
    refresh()
    return BackupFiles.parse(name)!!
  }

  private suspend fun prune(keep: String? = null) {
    for (copy in BackupFiles.toRemove(listed.value, clock.now(), keep)) File(folder, copy.name).delete()
    refresh()
  }

  /**
   * Reads the folder here, on the worker, and hands the list over on the main thread. The screen showing it can then
   * never be drawn from the worker, whatever dispatcher its collector happens to run on.
   */
  private suspend fun refresh() {
    val copies = list()
    withContext(NonCancellable + Dispatchers.Main.immediate) { listed.value = copies }
  }

  private fun list(): List<BackupCopy> = BackupFiles.copies(folder.list()?.toList().orEmpty())

  private suspend fun <T> work(block: suspend () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

  private fun openForWriting(uri: Uri) =
    try {
      context.contentResolver.openOutputStream(uri, "wt")
    } catch (_: FileNotFoundException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    } ?: context.contentResolver.openOutputStream(uri, "w") ?: throw FileNotFoundException("Can't write there")

  private fun displayName(uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
          if (c.moveToFirst()) c.getString(0) else null
        }
      }
      .getOrNull()

  private fun appVersion(): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

  private companion object {
    const val DAILY_KEY = "daily_backups"
  }
}
