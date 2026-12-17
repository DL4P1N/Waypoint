package io.github.dl4p1n.waypoint.sync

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
 * Background syncs while paired (docs/design/sync-design.md 2.6): every 15 minutes, and once 5 seconds after a change or
 * when the network comes back with changes waiting. Both wait for a network. Nothing is scheduled while unpaired, and
 * Stop syncing cancels both.
 */
object SyncWork {
  const val PERIODIC = "sync-every-15-minutes"
  const val SOON = "sync-soon"

  private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

  /** Starts the 15-minute sync, once paired. Keeps one already running. The first runs 15 minutes from now. */
  fun schedule(context: Context) {
    val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).setInitialDelay(15, TimeUnit.MINUTES).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
  }

  /** A sync 5 seconds from now, or when the network is back. A newer change moves it on, so a burst of edits is one sync. */
  fun soon(context: Context, delaySeconds: Long = 5) {
    val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
  }

  fun cancel(context: Context) {
    val work = WorkManager.getInstance(context)
    work.cancelUniqueWork(PERIODIC)
    work.cancelUniqueWork(SOON)
  }
}

/** Runs one sync. A phone that isn't paired does nothing and makes no socket. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    WaypointApp.of(applicationContext).sync.syncNow()
    return Result.success()
  }
}
