package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.todo.SharedIn
import io.github.dl4p1n.waypoint.todo.WidgetChecks
import io.github.dl4p1n.waypoint.todo.WidgetSnapshot
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * The app group folder the app shares with its extensions. It hands the Up next widget its rows: the app writes [WidgetSnapshot] as up-next.json in the app group's folder, which
 * the widget extension can read too, then asks WidgetKit to draw again. WidgetKit is Swift-only, so the Swift app
 * connects this once at launch ([connectWidget]) with the app group it can use and a reload to call.
 *
 * With no app group (an install whose signing didn't register one), nothing is written and the widget says "Open
 * Waypoint". The app works the same either way. All on the main thread.
 *
 * The other way round, it reads what the extensions left for the app: rows checked off on the widget ([WidgetChecks])
 * and text shared from another app ([SharedIn]).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object WidgetBridge {
  private var group: String? = null
  private var reload: (() -> Unit)? = null
  private var latest: String? = null
  private var written: String? = null
  private var said = false

  fun connect(group: String?, reload: () -> Unit) {
    this.group = group?.takeIf { it.isNotBlank() }
    this.reload = reload
    StartupSteps.step("widget connected: ${if (this.group == null) "no app group" else "app group ${this.group}"}")
    write()
  }

  /** The widget's rows changed (or may have): written and redrawn when they differ from the last ones. */
  fun publish(snapshot: WidgetSnapshot) {
    latest = snapshot.toJson()
    write()
  }

  private fun write() {
    val json = latest ?: return
    val group = group ?: return
    if (json == written) return
    val folder = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(group)?.path
    if (folder == null) {
      if (!said) appLog("Waypoint widget: the app group $group has no folder, so the widget can't be given its rows")
      said = true
      return
    }
    val ok = NSString.create(string = json).writeToFile("$folder/${WidgetSnapshot.FILE_NAME}", atomically = true, encoding = NSUTF8StringEncoding, error = null)
    if (!ok) {
      appLog("Waypoint widget: writing ${WidgetSnapshot.FILE_NAME} failed")
      return
    }
    written = json
    redraw()
  }

  private fun redraw() {
    try {
      reload?.invoke()
    } catch (e: Throwable) {
      CrashLog.record("Reloading the widget failed", e)
    }
  }

  private fun folder(name: String): String? = group?.let { NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(it)?.path }?.let { "$it/$name" }

  private fun checksFolder(): String? = folder(WidgetChecks.FOLDER)

  private fun names(folder: String): List<String> = NSFileManager.defaultManager.contentsOfDirectoryAtPath(folder, error = null)?.map { it.toString() }.orEmpty()

  /** What the share extension left ([SharedIn]), oldest first: each file's name and its words (null when unreadable). */
  fun sharedIn(): List<Pair<String, String?>> {
    val folder = folder(SharedIn.FOLDER) ?: return emptyList()
    return SharedIn.order(names(folder)).map { it to NSString.stringWithContentsOfFile("$folder/$it", NSUTF8StringEncoding, null) }
  }

  /** Takes the shared files [names] away once the app has added them. */
  fun clearShared(names: List<String>) {
    val folder = folder(SharedIn.FOLDER) ?: return
    for (name in names) NSFileManager.defaultManager.removeItemAtPath("$folder/$name", error = null)
  }

  /** The files the widget left for rows checked off on it ([WidgetChecks]). */
  fun checks(): List<String> {
    val folder = checksFolder() ?: return emptyList()
    return names(folder)
  }

  /** Takes the files [names] away once the app has dealt with them, and has the widget draw again without its checks. */
  fun clearChecks(names: List<String>) {
    val folder = checksFolder() ?: return
    for (name in names) NSFileManager.defaultManager.removeItemAtPath("$folder/$name", error = null)
    redraw()
  }
}

/**
 * Connects the Up next widget. Swift calls this as `WidgetBridgeKt.connectWidget(appGroup:reload:)` once at launch,
 * after `startWaypoint()`, with the app group it resolved (or nil) and a closure that calls
 * `WidgetCenter.shared.reloadAllTimelines()`.
 */
@Suppress("unused")
fun connectWidget(appGroup: String?, reload: () -> Unit) {
  WidgetBridge.connect(appGroup, reload)
}
