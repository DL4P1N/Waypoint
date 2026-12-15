package io.github.dl4p1n.waypoint.sync.engine

import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal actual fun syncLock(): SyncLock =
  object : SyncLock {
    private val lock = ReentrantLock()

    override fun <T> locked(block: () -> T): T = lock.withLock(block)
  }

/** A file written whole: to a .partial beside it first, then renamed over it. */
actual fun fileTextStorage(path: String): TextStorage =
  object : TextStorage {
    private val file = File(path)

    override val exists: Boolean get() = file.exists()

    override fun read(): String? = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()

    override fun write(text: String) {
      file.parentFile?.mkdirs()
      val partial = File(file.parentFile, file.name + ".partial")
      partial.writeText(text, Charsets.UTF_8)
      if (!partial.renameTo(file)) {
        file.delete()
        partial.renameTo(file)
      }
    }
  }
