package io.github.dl4p1n.waypoint.widget

import androidx.room.InvalidationTracker
import io.github.dl4p1n.waypoint.WaypointApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the Up next widget in step with the app: any change to the items or the calendars' events, from To do, a
 * reminder's buttons, the widget's own boxes, a calendar read or a sync, redraws it a moment later. Changes close
 * together are drawn once.
 */
object WidgetUpdates {
  private const val SETTLE_MS = 500L
  private var pending: Job? = null

  fun watch(app: WaypointApp) {
    app.database.invalidationTracker.addObserver(
      object : InvalidationTracker.Observer(arrayOf("items", "calendar_occurrences", "calendars")) {
        override fun onInvalidated(tables: Set<String>) = soon(app)
      }
    )
  }

  /** Redraws the widget once things settle. */
  @Synchronized
  fun soon(app: WaypointApp) {
    pending?.cancel()
    pending =
      app.scope.launch {
        delay(SETTLE_MS)
        UpNextWidget.refresh(app)
      }
  }
}
