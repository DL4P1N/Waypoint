package io.github.dl4p1n.waypoint.data.calendar

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.dl4p1n.waypoint.WaypointApp
import java.util.concurrent.TimeUnit

/**
 * Reading calendar links in the background (docs/design/general-calendar-plan.md 2.1): once every 6 hours on any network,
 * and soon after the app opens, when a link is due (an hour after its last good read, longer after failures). Only
 * links the user added are read, and nothing at all while "Read calendar links" is off: [cancel] stops both.
 */
object CalendarWork {
  const val PERIODIC = "calendars-every-6-hours"
  const val SOON = "calendars-soon"

  private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

  fun schedule(context: Context) {
    val request = PeriodicWorkRequestBuilder<CalendarWorker>(6, TimeUnit.HOURS).setConstraints(network).setInitialDelay(6, TimeUnit.HOURS).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
  }

  /** A read of whatever is due, as soon as there's a network. */
  fun soon(context: Context) {
    val request = OneTimeWorkRequestBuilder<CalendarWorker>().setConstraints(network).build()
    WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, request)
  }

  fun cancel(context: Context) {
    val work = WorkManager.getInstance(context)
    work.cancelUniqueWork(PERIODIC)
    work.cancelUniqueWork(SOON)
  }
}

/** Reads the calendars that are due. With the switch off it does nothing and makes no connection. */
class CalendarWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val app = WaypointApp.of(applicationContext)
    app.schedule.refresh()
    app.alarms.rearm()
    return Result.success()
  }
}
