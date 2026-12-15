package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

internal actual fun syncLock(): SyncLock =
  object : SyncLock {
    private val lock = NSRecursiveLock()

    override fun <T> locked(block: () -> T): T {
      lock.lock()
      try {
        return block()
      } finally {
        lock.unlock()
      }
    }
  }

/**
 * A file written whole (NSString's atomic write: a temporary file, then a rename), in a folder kept out of iCloud and
 * computer backups, as Android keeps sync's files in its no-backup folder. The mark is set on the folder and on the
 * file after each write, since an atomic write makes a new file.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun fileTextStorage(path: String): TextStorage =
  object : TextStorage {
    private val folder = path.substringBeforeLast('/', "")

    override val exists: Boolean get() = NSFileManager.defaultManager.fileExistsAtPath(path)

    override fun read(): String? = if (exists) NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null) else null

    override fun write(text: String) {
      if (folder.isNotEmpty()) {
        NSFileManager.defaultManager.createDirectoryAtPath(folder, withIntermediateDirectories = true, attributes = null, error = null)
        excludeFromBackup(folder)
      }
      val written = NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
      if (!written) throw IllegalStateException("Couldn't write a sync file")
      excludeFromBackup(path)
    }
  }

@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackup(path: String) {
  NSURL.fileURLWithPath(path).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
}

/** The folder for sync's own files on the iPhone: Application Support/Sync, kept out of backups by [fileTextStorage]. */
fun iosSyncFolder(): String {
  val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as String?
  return (support ?: (platform.Foundation.NSHomeDirectory() + "/Library/Application Support")) + "/Sync"
}
