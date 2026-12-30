package io.github.dl4p1n.waypoint.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.dl4p1n.waypoint.data.Migrations
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.openAt
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.toKotlinLocalDateTime

/** Where the copies on the phone are kept, and a damaged database set aside ([DamagedData]). */
internal fun backupsFolder(context: Context): File = File(context.filesDir, "backups")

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
 *
 * When the data here is damaged, the copy from before a restore can't be made, since it reads every row. Then the
 * damaged database is kept as it is, file for file, and the restore is made ready as a new database that goes in at
 * the next start ([WaitingRestore]), as on the iPhone.
 */
class Backups(
  private val context: Context,
  private val db: WaypointDatabase,
  private val clock: Now,
  val folder: File = backupsFolder(context),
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

  private val dailyMissed = MutableStateFlow(false)

  /** Whether the last daily copy that was due couldn't be made, so Settings says so until one is. */
  val dailyFailed: StateFlow<Boolean> = dailyMissed.asStateFlow()

  fun setDaily(on: Boolean) {
    prefs.edit().putBoolean(DAILY_KEY, on).apply()
    dailyOn.value = on
  }

  /** Whether this phone is paired, so a restore reaches the other devices too and the question says so. */
  val paired: Boolean get() = syncDevice() != null

  /** The app's database file, or null for one that's only in memory. */
  private val live: File? get() = db.openHelper.databaseName?.let(context::getDatabasePath)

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
          dailyMissed.value = false
          prune()
          true
        }
      }
      .getOrElse {
        if (it !is CancellationException) dailyMissed.value = BackupFiles.isDue(listed.value, clock.now())
        false
      }

  /** Reads a picked file into the app's own storage and checks it, without changing anything. */
  suspend fun prepare(uri: Uri): Prepared =
    work {
      val temp = pickedFile()
      copiedIn(temp) { context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Nothing to read") }
        ?: readable(temp) { checked(temp, keep = null) { madeAt -> madeAt?.let { BackupFiles.label(it.atZone(zone()).toLocalDateTime()) } } }
    }

  /** The same for one of the copies on the phone. That copy is never cleared out by the restore that uses it. */
  suspend fun prepare(copy: BackupCopy): Prepared =
    work {
      val temp = pickedFile()
      copiedIn(temp) { File(folder, copy.name).inputStream() } ?: readable(temp) { checked(temp, keep = copy.name) { BackupFiles.label(copy.at) } }
    }

  /**
   * Copies a file in to be checked. Null once it's in, or else what to say. A file that couldn't be copied was never
   * looked at, so it isn't called "not a backup": a phone that's too full says so, and anything else says the copy
   * didn't work.
   */
  private inline fun copiedIn(temp: File, open: () -> InputStream): Prepared.Problem? =
    try {
      open().use { stream -> temp.outputStream().use { stream.copyTo(it) } }
      null
    } catch (e: Exception) {
      DatabaseCopy.deleteWithJournal(temp)
      Prepared.Problem(if (noRoom(e)) BackupWords.NO_ROOM else BackupWords.CANT_COPY)
    }

  /** A file that was copied in and can't be read as a database at all, such as one cut short, is turned down the same way as one that isn't a backup. */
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
   *
   * Only when the data here is damaged ([DatabaseCopy.damage]), the restore goes in at the next start instead
   * ([BackupWords.RESTORE_WAITS]): rows can't be put back into a damaged file. When its rows can't be read, so the
   * copy from before the restore can't be made, the damaged database is kept in its place, as it is. Anything else
   * that stops the copy, such as a full phone, stops the restore with nothing changed, and so does a damaged database
   * that can't be kept.
   */
  suspend fun restore(pending: PendingRestore): String =
    work {
      val file = File(context.noBackupFilesDir, "restoring.db").also(DatabaseCopy::deleteWithJournal)
      try {
        if (!pending.file.renameTo(file) || DatabaseCopy.check(file) !is BackupCheck.Ok) return@work BackupWords.RESTORE_FAILED
        // Looked for before Room meets it: Android deletes a database the moment one of Room's statements finds it damaged.
        val live = live
        val damage = live?.let(DatabaseCopy::damage) ?: Damage.NONE
        if (live != null && damage == Damage.ROWS) keepDamaged(live) else saveCopy(beforeRestore = true)
        val backup =
          Room.databaseBuilder(context, WaypointDatabase::class.java, file.absolutePath).addMigrations(*Migrations.ALL).build()
        try {
          if (live == null || damage == Damage.NONE) {
            DatabaseCopy.replace(db, backup.openHelper.writableDatabase, syncSchema(), instant().toEpochMilli(), syncDevice())
            // An earlier restore still waiting for the next start would go in over this one.
            dropWaiting()
          } else {
            makeReady(live, backup.openHelper.writableDatabase)
          }
        } finally {
          backup.close()
        }
        prune(keep = pending.keep)
        // What the damage took is back, or will be at the next start: nothing left to say about beginning again empty.
        DamagedData.restored(context.noBackupFilesDir)
        if (damage == Damage.NONE) BackupWords.RESTORED else BackupWords.RESTORE_WAITS
      } catch (_: Exception) {
        BackupWords.RESTORE_FAILED
      } finally {
        DatabaseCopy.deleteWithJournal(pending.file)
        DatabaseCopy.deleteWithJournal(file)
        refresh()
      }
    }
      .also { if (it == BackupWords.RESTORED) afterRestore() }

  /**
   * Once the app has started: what follows a restore that went in at this start ([WaitingRestore.putInPlace], which
   * [putInPlace] says it did), or at an earlier one that was cut short before this ran. Sync's cursors start over and
   * the alarms are set again, as after any restore.
   */
  suspend fun finishRestore(putInPlace: Boolean = false) {
    val due = work { live?.let { !WaitingRestore.file(context, it).exists() } != false && (putInPlace || prefs.getBoolean(WAITING_KEY, false)) }
    if (!due) return
    afterRestore()
    prefs.edit().remove(WAITING_KEY).apply()
  }

  /**
   * Keeps the damaged database as it is, file for file, with its write-ahead log, which holds its newest changes
   * (the "-shm" beside them is only an index SQLite makes again). It stands in for the copy from before the restore.
   * It isn't a backup, so it's never listed; [BackupNames.damagedToRemove] clears it out. Throws when it can't be kept.
   */
  private fun keepDamaged(live: File) {
    DamagedData.keep(folder, live, clock.now())
  }

  /**
   * Makes the restore ready as a new database, set up as the app's own, and leaves it for the next start
   * ([WaitingRestore]). The rows go in as into the app's own, with sync's restore rule, from what sync knew in the
   * damaged data as far as that can be read. Until the last rename nothing has changed.
   */
  private fun makeReady(live: File, backup: SupportSQLiteDatabase) {
    val syncBefore = DatabaseCopy.syncBeforeDamaged(live, syncDevice())
    val place = File(context.noBackupFilesDir, "restored").apply { deleteRecursively() }
    try {
      check(place.mkdirs()) { "No room to make the restore ready" }
      val file = File(place, live.name)
      val made = WaypointDatabase.openAt(context, file)
      try {
        DatabaseCopy.fill(made, backup, syncSchema(), instant().toEpochMilli()) { syncBefore }
      } finally {
        made.close()
      }
      DatabaseCopy.seal(file)
      // Set first: if the app is closed between this and the next start's work, that start still finishes it.
      prefs.edit().putBoolean(WAITING_KEY, true).commit()
      Files.move(file.toPath(), WaitingRestore.file(context, live).toPath(), StandardCopyOption.ATOMIC_MOVE)
    } finally {
      place.deleteRecursively()
    }
  }

  private fun dropWaiting() {
    val waiting = live?.let { WaitingRestore.file(context, it) } ?: return
    waiting.delete()
    File(waiting.path + ".partial").delete()
    prefs.edit().remove(WAITING_KEY).apply()
  }

  /** Whether [e] is the phone having no room left for a file (ENOSPC), which a failed write carries with it. */
  private fun noRoom(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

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
    // While the app has begun again empty after damage, the copies from before it stay ([DamagedData.mayClear]).
    val emptiedAt = DamagedData.emptiedAt(context.noBackupFilesDir)
    for (copy in BackupFiles.toRemove(listed.value, clock.now(), keep)) if (DamagedData.mayClear(copy.at, emptiedAt)) File(folder, copy.name).delete()
    for (name in BackupNames.damagedToRemove(folder.list()?.toList().orEmpty(), clock.now().toKotlinLocalDateTime())) File(folder, name).delete()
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

    /** Set while a restore over damaged data waits for the next start, until what follows a restore has run. */
    const val WAITING_KEY = PhoneBackups.WAITING_KEY
  }
}
