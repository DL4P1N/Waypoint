package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.data.DatabasePlace
import kotlin.concurrent.AtomicInt
import kotlin.coroutines.cancellation.CancellationException
import kotlin.experimental.ExperimentalNativeApi
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineExceptionHandler
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSLock
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * What went wrong, kept where it can be read afterwards: the full Kotlin stack trace in the app's log (NSLog, in
 * pieces, since the log cuts long lines) and added to Documents/crash.txt, which CI prints and keeps when the app
 * stops. Kotlin/Native ends the app on an exception nothing caught and only says why on stderr, which nothing reads
 * on a phone, so without this a crash leaves no trace.
 *
 * [install] is the first thing the app does (WaypointPhone.get). [handler] is for the app's own coroutines: what fails
 * there is written down and the app keeps running, as one failed read or sync shouldn't take the whole app down.
 */
@OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class, BetaInteropApi::class)
object CrashLog {
  const val FILE = "crash.txt"

  /** Log lines are cut at about 1 KB; each piece stays well under. */
  private const val PIECE = 800

  /** The file keeps about this many trailing characters. */
  private const val KEPT = 64 * 1024

  private val installed = AtomicInt(0)
  private val lock = NSLock()

  /** Writes down any exception nothing caught, then lets Kotlin end the app as it would have (stderr included). */
  fun install() {
    if (!installed.compareAndSet(0, 1)) return
    setUnhandledExceptionHook { error ->
      record("The app stopped: an exception nothing caught", error)
      terminateWithUnhandledException(error)
    }
  }

  /** For the app's coroutine scopes: writes the failure down and lets the app carry on. */
  val handler: CoroutineExceptionHandler =
    CoroutineExceptionHandler { _, error ->
      if (error !is CancellationException) record("Caught in the app's work (the app keeps running)", error)
    }

  /** Writes [error] down under [what]. Never throws: it runs while the app is already failing. */
  fun record(what: String, error: Throwable) {
    try {
      val text = "Waypoint: $what at ${NSDate()}\n${error.stackTraceToString()}\n"
      val pieces = text.chunked(PIECE)
      pieces.forEachIndexed { at, piece -> appLog("Waypoint crash (${at + 1}/${pieces.size}): $piece") }
      append(text)
    } catch (_: Throwable) {
      // Nothing more can be done; the original failure goes on as it would have.
    }
  }

  private fun append(text: String) {
    lock.lock()
    try {
      val path = DatabasePlace().folder + "/" + FILE
      val before = if (NSFileManager.defaultManager.fileExistsAtPath(path)) NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null).orEmpty() else ""
      NSString.create(string = (before + text + "\n").takeLast(KEPT)).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    } finally {
      lock.unlock()
    }
  }
}
