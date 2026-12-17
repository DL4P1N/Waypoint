package io.github.dl4p1n.waypoint.sync.engine

/**
 * A lock that the thread holding it can take again, for the few places sync state is read and written from more than
 * one thread (the identity file, staged pages). ReentrantLock on Android and the JVM, NSRecursiveLock on the iPhone.
 */
interface SyncLock {
  fun <T> locked(block: () -> T): T
}

internal expect fun syncLock(): SyncLock

/**
 * One small text file that sync keeps beside the database, never in it (docs/design/sync-design.md 1.5): the identity file,
 * or the private rows. A write replaces the whole file at once, so a crash never leaves half of one.
 */
interface TextStorage {
  /** Whether the file is there at all. */
  val exists: Boolean

  /** The file's text, or null when it isn't there or can't be read. */
  fun read(): String?

  fun write(text: String)
}

/**
 * The file at [path]. On the iPhone it is kept out of iCloud and Finder backups (NSURLIsExcludedFromBackupKey), as
 * Android keeps its copy in the no-backup folder, so a restored phone can't come back as this one by itself.
 */
expect fun fileTextStorage(path: String): TextStorage

/** A file held in memory, for tests and previews. */
class MemoryTextStorage(private var text: String? = null) : TextStorage {
  override val exists: Boolean get() = text != null

  override fun read(): String? = text

  override fun write(text: String) {
    this.text = text
  }
}
