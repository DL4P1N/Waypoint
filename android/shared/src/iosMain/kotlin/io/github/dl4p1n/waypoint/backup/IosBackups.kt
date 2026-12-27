package io.github.dl4p1n.waypoint.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSError
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSUnderlyingErrorKey
import platform.posix.ENOSPC
import platform.posix.rename
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask

/** [BackupDisk] on NSFileManager. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosBackupDisk : BackupDisk {
  private val files get() = NSFileManager.defaultManager

  override fun list(folder: String): List<String> = files.contentsOfDirectoryAtPath(folder, error = null)?.map { it.toString() }.orEmpty()

  override fun exists(path: String): Boolean = files.fileExistsAtPath(path)

  override fun delete(path: String) {
    if (files.fileExistsAtPath(path)) files.removeItemAtPath(path, error = null)
  }

  override fun move(from: String, to: String) {
    // A rename takes the old file's place in one step, so there's never a moment with none. Where it can't (another
    // volume), the file is moved the slower way.
    if (rename(from, to) == 0) return
    delete(to)
    check(files.moveItemAtPath(from, toPath = to, error = null)) { "Couldn't name the copy" }
  }

  override fun copy(from: String, to: String) {
    delete(to)
    memScoped {
      val problem = alloc<ObjCObjectVar<NSError?>>()
      if (files.copyItemAtPath(from, toPath = to, error = problem.ptr)) return
      // What's left of a copy cut short never stays.
      delete(to)
      if (noRoom(problem.value)) throw NoRoomException()
      error("Couldn't copy the file")
    }
  }

  /** Whether [problem], or what's under it, is the phone having no room left: Cocoa's own error for it, or POSIX's ENOSPC. */
  private fun noRoom(problem: NSError?): Boolean {
    var at = problem
    repeat(4) {
      val error = at ?: return false
      if (error.domain == NSCocoaErrorDomain && error.code == NSFileWriteOutOfSpaceError) return true
      if (error.domain == NSPOSIXErrorDomain && error.code == ENOSPC.toLong()) return true
      at = error.userInfo[NSUnderlyingErrorKey] as? NSError
    }
    return false
  }

  override fun makeFolder(path: String) {
    files.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
  }
}

/**
 * The iPhone's backups: the copies in Application Support/Backups (Android keeps its own in the app's files folder),
 * files on their way in or out in the app's temporary folder, and SQLite bundled with the app. The iPhone has no
 * migrations, so it restores backups at its own schema version, from either phone. [place] is where the app's own
 * database is, for a restore over damaged data, which goes in at the next start ([putWaitingRestoreInPlace]).
 */
fun iosPhoneBackups(
  db: WaypointDatabase,
  place: DatabasePlace,
  prefs: KeyValues,
  appVersion: String,
  syncSchema: () -> SyncSchema?,
  syncDevice: () -> String?,
  afterRestore: suspend () -> Unit,
): PhoneBackups {
  val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as String?
  val folder = (support ?: (NSHomeDirectory() + "/Library/Application Support")) + "/Backups"
  val driver = BundledSQLiteDriver()
  return PhoneBackups(
    db = db,
    folder = folder,
    workFolder = NSTemporaryDirectory().trimEnd('/') + "/Backups",
    disk = IosBackupDisk(),
    open = { driver.open(it) },
    prefs = prefs,
    madeBy = "ios",
    appVersion = appVersion,
    oldest = PhoneBackups.OLDEST,
    syncSchema = syncSchema,
    syncDevice = syncDevice,
    afterRestore = afterRestore,
    livePath = databaseFile(place),
    fresh = { waypointDatabaseBuilder(DatabasePlace(it)).build() },
  )
}

private fun databaseFile(place: DatabasePlace): String = place.folder + "/" + WaypointDatabase.FILE_NAME

/**
 * Before the database in [place] is opened: moves in a restore that was waiting for this start, made when the data
 * here was damaged ([StagedRestore]), and says whether it did. Never throws: a start goes on with the data it has.
 */
fun putWaitingRestoreInPlace(place: DatabasePlace): Boolean =
  runCatching { StagedRestore.putInPlace(IosBackupDisk(), databaseFile(place)) { BundledSQLiteDriver().open(it) } }.getOrDefault(false)
