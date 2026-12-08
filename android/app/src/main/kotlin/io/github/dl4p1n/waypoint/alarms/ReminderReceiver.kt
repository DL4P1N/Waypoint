package io.github.dl4p1n.waypoint.alarms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import java.time.LocalDate
import kotlinx.coroutines.launch

/** The alarm going off, and the Done and Not now buttons on a reminder. Only this app can send these. */
class ReminderReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    app.scope.launch {
      try {
        val itemId = intent.getLongExtra(EXTRA_ITEM, -1)
        when (intent.action) {
          ACTION_FIRE -> app.catchUp()
          ACTION_DONE -> {
            val dueOn = intent.getStringExtra(EXTRA_DUE_ON)?.let(LocalDate::parse)
            app.repository.doneFromNotification(itemId, dueOn)?.let { app.notifier.reply(itemId, it) } ?: app.notifier.cancel(listOf(itemId))
          }
          ACTION_NOT_NOW -> {
            val reminderId = intent.getLongExtra(EXTRA_REMINDER, -1).takeIf { it >= 0 }
            app.repository.notNow(itemId, reminderId)?.let { app.notifier.reply(itemId, it) } ?: app.notifier.cancel(listOf(itemId))
          }
        }
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_FIRE = "io.github.dl4p1n.waypoint.action.FIRE"
    const val ACTION_DONE = "io.github.dl4p1n.waypoint.action.DONE"
    const val ACTION_NOT_NOW = "io.github.dl4p1n.waypoint.action.NOT_NOW"
    const val EXTRA_ITEM = "item_id"
    const val EXTRA_REMINDER = "reminder_id"
    const val EXTRA_DUE_ON = "due_on"
  }
}

/**
 * Sets the alarm again whenever the system may have dropped or moved it: after the phone restarts, after the app is
 * updated, when the time or time zone changes, and when exact alarms are allowed or taken away. Anything missed while
 * the phone was off goes out now.
 */
class SystemEventsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action !in handled) return
    val app = WaypointApp.of(context)
    val pending = goAsync()
    app.scope.launch {
      try {
        app.catchUp()
      } finally {
        pending.finish()
      }
    }
  }

  private val handled =
    setOf(
      Intent.ACTION_BOOT_COMPLETED,
      Intent.ACTION_MY_PACKAGE_REPLACED,
      Intent.ACTION_TIME_CHANGED,
      Intent.ACTION_TIMEZONE_CHANGED,
      "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
    )
}
