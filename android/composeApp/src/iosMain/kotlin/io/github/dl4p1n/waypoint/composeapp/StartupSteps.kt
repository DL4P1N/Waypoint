package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.data.DatabasePlace
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSDate
import platform.Foundation.NSLock
import platform.Foundation.NSLog
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile

/**
 * Where the app has got to since it started, so a launch that stops with no crash report (the system ending it, say)
 * still shows the last thing it was doing: each step goes to the app's log as "Waypoint step: …" and into
 * Documents/startup.txt, written afresh by each launch, which CI prints when the app isn't running. Only the first
 * [KEPT] steps are kept in the file; the log has them all. Safe from any thread.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
object StartupSteps {
  const val FILE = "startup.txt"
  private const val KEPT = 300

  private val lock = NSLock()
  private val lines = ArrayList<String>()

  fun step(what: String) {
    val thread = if (NSThread.isMainThread) "main" else "background"
    NSLog("%@", "Waypoint step: $what ($thread)")
    lock.lock()
    try {
      if (lines.size >= KEPT) return
      lines += "${NSDate()} [$thread] $what"
      NSString.create(string = lines.joinToString("\n", postfix = "\n"))
        .writeToFile(DatabasePlace().folder + "/" + FILE, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    } catch (_: Throwable) {
      // A step that can't be written down mustn't stop the app.
    } finally {
      lock.unlock()
    }
  }
}
