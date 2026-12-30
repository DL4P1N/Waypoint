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
import io.github.dl4p1n.waypoint.sync.engine.SyncRestore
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

  /** Copies [from] to [to], replacing what's there. Throws [NoRoomException] when it knows the phone is too full for it. */
  fun copy(from: String, to: String)

  fun makeFolder(path: String)
}

/** A copy that couldn't be made because the phone has no room left for it. */
class NoRoomException(cause: Throwable? = null) : Exception("No room left on the phone", cause)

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
 *
 * When the data here is damaged, the copy from before a restore can't be made, since it reads every row. Then the
 * damaged database is kept as it is, file for file, and the restore is made ready as a new database that goes in at
 * the next start ([StagedRestore]). That needs [livePath], the app's database file, and [fresh], which opens a new,
 * empty database in a folder; without them a restore over damaged data says it didn't work, and changes nothing.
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
  private val livePath: String? = null,
  private val fresh: ((folder: String) -> WaypointDatabase)? = null,
) {
  private val lock = Mutex()
  private val listed = MutableStateFlow(list())
  private val dailyOn = MutableStateFlow(prefs.getBoolean(DAILY_KEY) ?: true)

  /** The copies on the phone, newest first. */
  val copies: StateFlow<List<SavedCopy>> = listed.asStateFlow()

  /** Whether a copy is made each day the app runs. On by default, as on the PC and Android. */
  val daily: StateFlow<Boolean> = dailyOn.asStateFlow()

  private val dailyMissed = MutableStateFlow(false)

  /** Whether the last daily copy that was due couldn't be made, so Settings says so until one is. */
  val dailyFailed: StateFlow<Boolean> = dailyMissed.asStateFlow()

  fun setDaily(on: Boolean) {
    prefs.putBoolean(DAILY_KEY, on)
    dailyOn.value = on
  }

  /** Whether this phone is paired, so a restore reaches the other devices too and the question says so. */
  val paired: Boolean get() = syncDevice() != null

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
        dailyMissed.value = false
        prune()
        true
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      dailyMissed.value = BackupNames.isDue(listed.value, localNow())
      false
    }

  /** Copies a picked file ([picked], readable now) into the work folder and checks it, without changing anything. */
  suspend fun prepare(picked: String): BackupChoice =
    work {
      val temp = pickedFile()
      copiedIn(picked, temp) ?: readable(temp) {
        checked(temp, keep = null) { madeAt -> madeAt?.let { runCatching { BackupNames.label(Instant.parse(it).toLocalDateTime(zone())) }.getOrNull() } }
      }
    }

  /** The same for one of the copies on the phone. That copy is never cleared out by the restore that uses it. */
  suspend fun prepare(copy: SavedCopy): BackupChoice =
    work {
      val temp = pickedFile()
      copiedIn("$folder/${copy.name}", temp) ?: readable(temp) { checked(temp, keep = copy.name) { BackupNames.label(copy.at) } }
    }

  /** Lets go of a backup that won't be restored after all. */
  fun discard(chosen: ChosenBackup) = deleteWithJournal(chosen.path)

  /**
   * Replaces everything with the backup. How things are right now is saved first as a copy on the phone, so the
   * restore can be undone. The file is checked once more before anything is touched, and read through the same opening
   * of it: the phone may have cleared it away while the question was up, and an empty one must never replace anything.
   * Returns what to say.
   *
   * Only when that copy can't be made because the data here is damaged, the damaged database is kept instead, as it
   * is, and the restore goes in at the next start ([BackupWords.RESTORE_WAITS]). Anything else that stops the copy,
   * such as a full phone, stops the restore with nothing changed, and so does a damaged database that can't be kept.
   * Damage that lets every row be read but stops the write (in an index, say) ends the same way, with the usual copy.
   */
  suspend fun restore(chosen: ChosenBackup): String {
    val said =
      work {
        var waits = false
        try {
          if (!disk.exists(chosen.path)) return@work BackupWords.RESTORE_FAILED
          val backup = open(chosen.path)
          try {
            if (BackupSql.check(backup, oldest) !is BackupVerdict.Ok) return@work BackupWords.RESTORE_FAILED
            // A backup from an older app is given today's tables first. This is the copy made when it was picked.
            BackupSql.bringUpToDate(backup, migrations)
            if (!savedBeforeRestore()) {
              keepDamaged()
              waits = true
            } else if (!replaced(backup)) {
              // The rows could all be read, so the copy was made, but the damage stopped the write. Nothing changed.
              waits = true
            }
            if (waits) makeReady(backup)
          } finally {
            backup.close()
          }
          prune(keep = chosen.keep)
          if (waits) BackupWords.RESTORE_WAITS else BackupWords.RESTORED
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

  /**
   * Once the app has started: what follows a restore that went in at this start ([StagedRestore.putInPlace], which
   * [putInPlace] says it did), or at an earlier one that was cut short before this ran. Sync's cursors start over and
   * the notifications are set again, as after any restore.
   */
  suspend fun finishRestore(putInPlace: Boolean = false) {
    val due = work { livePath?.let { !disk.exists(it + StagedRestore.ENDING) } != false && (putInPlace || prefs.getBoolean(WAITING_KEY) == true) }
    if (!due) return
    afterRestore()
    prefs.remove(WAITING_KEY)
  }

  /**
   * The copy from before a restore. False when it can't be made because the data here is damaged, on a phone that can
   * put a new database in its place; anything else that stops it is thrown on.
   */
  private suspend fun savedBeforeRestore(): Boolean =
    try {
      saveCopy(beforeRestore = true)
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (livePath == null || fresh == null || !BackupSql.isDamage(e)) throw e
      false
    }

  /**
   * Puts the backup's rows in place of the app's, in one write. False when damage in the data here stopped it, on a
   * phone that can put a new database in its place: the write is undone, so nothing has changed.
   */
  private suspend fun replaced(backup: SQLiteConnection): Boolean {
    try {
      db.useWriterConnection { it.immediateTransaction<Unit> { BackupSql.replace(PooledSql(this), backup, syncSchema(), now().toEpochMilliseconds(), syncDevice()) } }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (livePath == null || fresh == null || !BackupSql.isDamage(e)) throw e
      return false
    }
    // An earlier restore still waiting for the next start would go in over this one.
    dropWaiting()
    return true
  }

  /**
   * Keeps the damaged database as it is, file for file, with its write-ahead log, which holds its newest changes
   * (the "-shm" beside them is only an index SQLite makes again). It stands in for the copy from before the restore.
   * It isn't a backup, so it's never listed; [BackupNames.damagedToRemove] clears it out. Throws when it can't be kept.
   */
  private suspend fun keepDamaged() {
    val live = livePath!!
    disk.makeFolder(folder)
    val target = "$folder/${BackupNames.damagedName(localNow(), disk.list(folder).toSet())}"
    fun copy() {
      disk.copy(live, "$target.partial")
      if (disk.exists("$live-wal")) disk.copy("$live-wal", "$target-wal")
      disk.move("$target.partial", target)
    }
    try {
      try {
        // While a write is held here nothing else changes the files.
        db.useWriterConnection { it.immediateTransaction<Unit> { copy() } }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Too damaged to start a write: copied as it lies.
        if (!BackupSql.isDamage(e)) throw e
        copy()
      }
    } catch (e: Throwable) {
      for (suffix in listOf("", "-wal", ".partial")) disk.delete(target + suffix)
      throw e
    }
  }

  /**
   * Makes the restore ready as a new database and leaves it beside the app's own for the next start
   * ([StagedRestore]). The rows go in as into the app's own, with sync's restore rule, from what sync knew in the
   * damaged data as far as that can be read ([SyncRestore.beforeDespiteDamage]). Until the last rename nothing has
   * changed.
   */
  private suspend fun makeReady(backup: SQLiteConnection) {
    val waiting = livePath!! + StagedRestore.ENDING
    val syncBefore =
      try {
        db.useReaderConnection { SyncRestore.beforeDespiteDamage(PooledSql(it), syncDevice(), BackupSql::isDamage) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Too damaged to read anything from.
        if (!BackupSql.isDamage(e)) throw e
        SyncRestore.beforeFromDamaged(syncDevice(), clock = null, clockRead = false, logged = emptyList())
      }
    val place = "$workFolder/restored"
    fun clear() = disk.list(place).forEach { disk.delete("$place/$it") }
    clear()
    disk.makeFolder(place)
    try {
      val made = fresh!!(place)
      try {
        made.useWriterConnection { it.immediateTransaction { BackupSql.fill(PooledSql(this), backup, syncSchema(), now().toEpochMilliseconds(), syncBefore) } }
      } finally {
        made.close()
      }
      val file = "$place/${WaypointDatabase.FILE_NAME}"
      StagedRestore.seal(file, open)
      // Set first: if the app is closed between this and the next start's work, that start still finishes it.
      prefs.putBoolean(WAITING_KEY, true)
      disk.move(file, "$waiting.partial")
      disk.move("$waiting.partial", waiting)
    } finally {
      clear()
    }
  }

  private fun dropWaiting() {
    val live = livePath ?: return
    for (suffix in listOf("", ".partial")) disk.delete(live + StagedRestore.ENDING + suffix)
    prefs.remove(WAITING_KEY)
  }

  /**
   * Copies a file in to be checked. Null once it's in, or else what to say. A file that couldn't be copied was never
   * looked at, so it isn't called "not a backup": a phone that's too full says so, and anything else says the copy
   * didn't work.
   */
  private fun copiedIn(from: String, temp: String): BackupChoice.Problem? =
    try {
      disk.copy(from, temp)
      null
    } catch (e: Exception) {
      deleteWithJournal(temp)
      BackupChoice.Problem(if (e is NoRoomException) BackupWords.NO_ROOM else BackupWords.CANT_COPY)
    }

  /** A file that was copied in and can't be read as a database at all, such as one cut short, is turned down the same way as one that isn't a backup. */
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
    for (name in BackupNames.damagedToRemove(disk.list(folder), localNow())) disk.delete("$folder/$name")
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

    /** Set while a restore over damaged data waits for the next start, until what follows a restore has run. */
    const val WAITING_KEY = "restore_waiting"

    /**
     * The oldest backup the iPhone restores: one from the version the iPhone started with, which is every backup an
     * iPhone has ever made. An older one than the app's own is brought up to date with
     * [io.github.dl4p1n.waypoint.data.SharedMigrations] before it's restored. A backup from before that can only come
     * from Android, whose older migrations the iPhone doesn't have.
     */
    const val OLDEST = SharedMigrations.FIRST_SHARED_VERSION
  }
}
