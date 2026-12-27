package io.github.dl4p1n.waypoint.backup

import androidx.room.deferredTransaction
import androidx.room.immediateTransaction
import androidx.room.migration.Migration
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.SharedMigrations
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.engine.PooledSql
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The few file operations backups need, each phone's own (the iPhone's NSFileManager; java.io in the JVM tests). */
interface BackupDisk {
  /** The names of the files in [folder], or none when it isn't there. */
  fun list(folder: String): List<String>

  fun exists(path: String): Boolean

  /** Deletes [path] if it's there. */
  fun delete(path: String)

  /** Moves [from] to [to], replacing what's there. */
  fun move(from: String, to: String)

  /** Copies [from] to [to], replacing what's there. */
  fun copy(from: String, to: String)

  fun makeFolder(path: String)
}

/** A backup that was checked and is waiting for the person to say Restore. [fromWhen] is for the question. */
class ChosenBackup internal constructor(internal val path: String, val fromWhen: String?, internal val keep: String? = null)

/** What came of choosing a backup: ready to ask about, or a plain reason it can't be used. */
sealed interface BackupChoice {
  data class Ready(val chosen: ChosenBackup) : BackupChoice

  data class Problem(val message: String) : BackupChoice
}

/**
 * Back up now, Restore a backup, and the daily copies kept on the phone, as Android's Backups does, for a phone that
 * opens SQLite through a driver (the iPhone). The file is Android's ([BackupSql]), so a backup moves between the
 * phones. Nothing goes online: Back up now writes a file in [workFolder] for the phone's own share sheet or file
 * picker, and the copies stay in [folder]. Every change waits its turn, so a daily copy never runs into a restore.
 *
 * Kept out of every file: the sync pairing (the identity file and its Keychain key live outside the database), the
 * PC's bank profiles (sync's private rows, also outside it), and the preferences that never leave a device
 * ([BackupFormat.NEVER_KEPT_UIDS]). A restore keeps this phone's sync identity, so it stays paired, as on Android.
 *
 * [open] opens a database file (SQLite bundled with the app). [oldest] is the oldest schema version this phone can
 * bring up to date: [OLDEST], the version the iPhone started with. A backup from an older app is brought up to date
 * with [migrations] before its rows are restored, on the copy of it in [workFolder] and never on the picked file.
 * [afterRestore] runs once a restore is in: reset sync's cursors and set the notifications again. [syncDevice] is the
 * id this phone is paired under, or null when it isn't paired, which decides how a restore is stamped ([SyncRestore]).
 */
class PhoneBackups(
  private val db: WaypointDatabase,
  val folder: String,
  private val workFolder: String,
  private val disk: BackupDisk,
  private val open: (String) -> SQLiteConnection,
  private val prefs: KeyValues,
  private val madeBy: String,
  private val appVersion: String,
  private val now: () -> Instant = { Clock.System.now() },
  private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
  private val oldest: Int = OLDEST,
  private val migrations: List<Migration> = SharedMigrations.ALL.toList(),
  private val syncSchema: () -> SyncSchema? = { null },
  private val syncDevice: () -> String? = { null },
  var afterRestore: suspend () -> Unit = {},
) {
  private val lock = Mutex()
  private val listed = MutableStateFlow(list())
  private val dailyOn = MutableStateFlow(prefs.getBoolean(DAILY_KEY) ?: true)

  /** The copies on the phone, newest first. */
  val copies: StateFlow<List<SavedCopy>> = listed.asStateFlow()

  /** Whether a copy is made each day the app runs. On by default, as on the PC and Android. */
  val daily: StateFlow<Boolean> = dailyOn.asStateFlow()

  fun setDaily(on: Boolean) {
    prefs.putBoolean(DAILY_KEY, on)
    dailyOn.value = on
  }

  /** The name Back up now gives its file. */
  fun suggestedName(): String = BackupNames.name(localNow())

  /**
   * Back up now: writes a backup into the work folder, named as the PC names one, and returns its path, for the share
   * sheet or file picker to save where the person picks. [discardOutgoing] lets go of it afterwards.
   */
  suspend fun backUp(): String =
    work {
      disk.makeFolder(workFolder)
      val path = "$workFolder/${suggestedName()}"
      writeCopy(path)
      path
    }

  /** Removes a file [backUp] wrote, once it's been saved elsewhere or the person changed their mind. */
  fun discardOutgoing(path: String) = deleteWithJournal(path)

  /** The daily copy, once a day while it's on. Never throws: a copy that can't be made now is tried next time. */
  suspend fun backUpIfDue(): Boolean =
    try {
      work {
        if (!dailyOn.value || !BackupNames.isDue(listed.value, localNow())) return@work false
        saveCopy(beforeRestore = false)
        prune()
        true
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }

  /** Copies a picked file ([picked], readable now) into the work folder and checks it, without changing anything. */
  suspend fun prepare(picked: String): BackupChoice =
    work {
      val temp = pickedFile()
      readable(temp) {
        disk.copy(picked, temp)
        checked(temp, keep = null) { madeAt -> madeAt?.let { runCatching { BackupNames.label(Instant.parse(it).toLocalDateTime(zone())) }.getOrNull() } }
      }
    }

  /** The same for one of the copies on the phone. That copy is never cleared out by the restore that uses it. */
  suspend fun prepare(copy: SavedCopy): BackupChoice =
    work {
      val temp = pickedFile()
      readable(temp) {
        disk.copy("$folder/${copy.name}", temp)
        checked(temp, keep = copy.name) { BackupNames.label(copy.at) }
      }
    }

  /** Lets go of a backup that won't be restored after all. */
  fun discard(chosen: ChosenBackup) = deleteWithJournal(chosen.path)

  /**
   * Replaces everything with the backup. How things are right now is saved first as a copy on the phone, so the
   * restore can be undone. The file is checked once more before anything is touched, and read through the same opening
   * of it: the phone may have cleared it away while the question was up, and an empty one must never replace anything.
   * Returns what to say.
   */
  suspend fun restore(chosen: ChosenBackup): String {
    val said =
      work {
        try {
          if (!disk.exists(chosen.path)) return@work BackupWords.RESTORE_FAILED
          val backup = open(chosen.path)
          try {
            if (BackupSql.check(backup, oldest) !is BackupVerdict.Ok) return@work BackupWords.RESTORE_FAILED
            // A backup from an older app is given today's tables first. This is the copy made when it was picked.
            BackupSql.bringUpToDate(backup, migrations)
            saveCopy(beforeRestore = true)
            db.useWriterConnection { it.immediateTransaction { BackupSql.replace(PooledSql(this), backup, syncSchema(), now().toEpochMilliseconds(), syncDevice()) } }
          } finally {
            backup.close()
          }
          prune(keep = chosen.keep)
          BackupWords.RESTORED
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          BackupWords.RESTORE_FAILED
        } finally {
          deleteWithJournal(chosen.path)
          refresh()
        }
      }
    if (said == BackupWords.RESTORED) afterRestore()
    return said
  }

  /** A file that can't be read at all, gone or cut short, is turned down the same way as one that isn't a backup. */
  private suspend fun readable(temp: String, read: suspend () -> BackupChoice): BackupChoice =
    try {
      read()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      deleteWithJournal(temp)
      BackupChoice.Problem(BackupWords.NOT_A_BACKUP)
    }

  private fun checked(temp: String, keep: String?, fromWhen: (String?) -> String?): BackupChoice {
    val checked = open(temp).let { c -> try { BackupSql.check(c, oldest) } finally { c.close() } }
    // One this phone has no way to bring up to date is turned down now, not after the person said Restore.
    val verdict = if (checked is BackupVerdict.Ok && BackupSql.steps(checked.schemaVersion, migrations) == null) BackupVerdict.Problem(BackupWords.OLDER) else checked
    return when (verdict) {
      is BackupVerdict.Ok -> BackupChoice.Ready(ChosenBackup(temp, fromWhen(verdict.madeAt), keep))
      is BackupVerdict.Problem -> {
        deleteWithJournal(temp)
        BackupChoice.Problem(verdict.message)
      }
    }
  }

  /** One file at a time waits to be restored, so choosing again replaces the last one. */
  private fun pickedFile(): String {
    disk.makeFolder(workFolder)
    return "$workFolder/restore-pick.db".also(::deleteWithJournal)
  }

  private suspend fun saveCopy(beforeRestore: Boolean): SavedCopy {
    disk.makeFolder(folder)
    val name = BackupNames.freeName(localNow(), beforeRestore, disk.list(folder).toSet())
    writeCopy("$folder/$name")
    refresh()
    return BackupNames.parse(name)!!
  }

  /** Writes a backup of the database to [target], through a partial file renamed at the end, so a copy cut short never looks finished. */
  private suspend fun writeCopy(target: String) {
    val partial = "$target.partial"
    deleteWithJournal(partial)
    try {
      val copy = open(partial)
      try {
        val info = BackupFormat.info(madeBy, appVersion, now())
        db.useReaderConnection { it.deferredTransaction { BackupSql.write(PooledSql(this), copy, info) } }
      } finally {
        copy.close()
      }
      deleteWithJournal(target)
      disk.move(partial, target)
    } finally {
      deleteWithJournal(partial)
    }
  }

  private fun prune(keep: String? = null) {
    for (copy in BackupNames.toRemove(listed.value, localNow(), keep)) disk.delete("$folder/${copy.name}")
    refresh()
  }

  private fun refresh() {
    listed.value = list()
  }

  private fun list(): List<SavedCopy> = BackupNames.copies(disk.list(folder))

  private fun localNow() = now().toLocalDateTime(zone())

  private fun deleteWithJournal(path: String) {
    for (suffix in listOf("", "-journal", "-wal", "-shm")) disk.delete(path + suffix)
  }

  private suspend fun <T> work(block: suspend () -> T): T = withContext(Dispatchers.IO) { lock.withLock { block() } }

  companion object {
    /** Android's key for the same switch. */
    const val DAILY_KEY = "daily_backups"

    /**
     * The oldest backup the iPhone restores: one from the version the iPhone started with, which is every backup an
     * iPhone has ever made. An older one than the app's own is brought up to date with
     * [io.github.dl4p1n.waypoint.data.SharedMigrations] before it's restored. A backup from before that can only come
     * from Android, whose older migrations the iPhone doesn't have.
     */
    const val OLDEST = SharedMigrations.FIRST_SHARED_VERSION
  }
}
