package io.github.dl4p1n.waypoint.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask

/** [BackupDisk] on NSFileManager. */
@OptIn(ExperimentalForeignApi::class)
class IosBackupDisk : BackupDisk {
  private val files get() = NSFileManager.defaultManager

  override fun list(folder: String): List<String> = files.contentsOfDirectoryAtPath(folder, error = null)?.map { it.toString() }.orEmpty()

  override fun exists(path: String): Boolean = files.fileExistsAtPath(path)

  override fun delete(path: String) {
    if (files.fileExistsAtPath(path)) files.removeItemAtPath(path, error = null)
  }

  override fun move(from: String, to: String) {
    delete(to)
    check(files.moveItemAtPath(from, toPath = to, error = null)) { "Couldn't name the copy" }
  }

  override fun copy(from: String, to: String) {
    delete(to)
    check(files.copyItemAtPath(from, toPath = to, error = null)) { "Couldn't copy the file" }
  }

  override fun makeFolder(path: String) {
    files.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
  }
}

/**
 * The iPhone's backups: the copies in Application Support/Backups (Android keeps its own in the app's files folder),
 * files on their way in or out in the app's temporary folder, and SQLite bundled with the app. The iPhone has no
 * migrations, so it restores backups at its own schema version, from either phone.
 */
fun iosPhoneBackups(
  db: WaypointDatabase,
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
  )
}
