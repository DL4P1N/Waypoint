package io.github.dl4p1n.waypoint.composeapp.background

import io.github.dl4p1n.waypoint.composeapp.IosApp
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

/**
 * Background refresh, the iPhone's stand-in for Android's 15-minute WorkManager sync: one BGAppRefreshTask, asked for
 * no sooner than 15 minutes ahead, and iOS picks the moment (often much later, and never while Background App Refresh
 * is off). Each run asks for the next, then syncs with the PC if the phone is paired and plans the notifications again
 * ([IosApp.backgroundWork]). This is the app's one registration: other background work joins [IosApp.backgroundWork]
 * rather than registering a second task.
 *
 * [register] must run before the app finishes launching, so Swift calls it from the App's init. The identifier is in
 * Info.plist's BGTaskSchedulerPermittedIdentifiers, and UIBackgroundModes has fetch.
 */
@OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)
object BackgroundRefresh {
  const val ID = "io.github.dl4p1n.waypoint.refresh"
  private const val EVERY_SECONDS = 15.0 * 60

  private var registered = false

  /** Registers the handler. Swift calls it once (`BackgroundRefresh.shared.register()`, in iOSApp.swift) before launch ends. */
  fun register() {
    if (registered) return
    registered = BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(ID, usingQueue = null) { task -> task?.let(::run) }
  }

  /** Asks for the next run, no sooner than 15 minutes from now. Asking again replaces the one waiting. */
  fun schedule() {
    if (!registered) return
    val request = BGAppRefreshTaskRequest(identifier = ID)
    request.earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(EVERY_SECONDS)
    BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null)
  }

  /** Stops asking, after Stop syncing (when nothing else needs the runs). */
  fun cancel() {
    BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(ID)
  }

  private fun run(task: BGTask) {
    schedule()
    val finished = AtomicBoolean(false)
    fun finish(ok: Boolean) {
      if (finished.compareAndSet(expectedValue = false, newValue = true)) task.setTaskCompletedWithSuccess(ok)
    }
    val work = IosApp.scope.launch { finish(runCatching { IosApp.backgroundWork() }.isSuccess) }
    task.expirationHandler = {
      work.cancel()
      finish(false)
    }
  }
}
