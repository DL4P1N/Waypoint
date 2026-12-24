package io.github.dl4p1n.waypoint.alarms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.cards.CardButton
import kotlinx.coroutines.launch

/**
 * The alarm going off, a reminder card's buttons other than Start, and a card swiped away. Only this app can send
 * these. Start opens the session card instead, so it goes straight to SessionActivity.
 */
class ReminderReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    app.scope.launch {
      try {
        val action = intent.action
        if (action == ACTION_FIRE) {
          app.catchUp()
          return@launch
        }
        if (action == ACTION_CALENDAR_GOT_IT) {
          intent.getStringExtra(EXTRA_CALENDAR_GROUP)?.let(app.notifier::cancelCalendarReminder)
          return@launch
        }
        val card = CardIntents.read(intent) ?: return@launch
        if (action == ACTION_DISMISSED) {
          app.cards.dismissed(card)
          return@launch
        }
        val button = buttons[action] ?: return@launch
        val reply = app.cards.answer(card, button)
        if (reply != null) app.notifier.reply(card.itemId, reply) else app.notifier.cancel(listOf(card.itemId))
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_FIRE = "io.github.dl4p1n.waypoint.action.FIRE"
    const val ACTION_DONE = "io.github.dl4p1n.waypoint.action.DONE"
    const val ACTION_GOT_IT = "io.github.dl4p1n.waypoint.action.GOT_IT"
    const val ACTION_NOT_NOW = "io.github.dl4p1n.waypoint.action.NOT_NOW"
    const val ACTION_MORE_TIME = "io.github.dl4p1n.waypoint.action.MORE_TIME"
    const val ACTION_SKIP = "io.github.dl4p1n.waypoint.action.SKIP"
    const val ACTION_TOOK_IT = "io.github.dl4p1n.waypoint.action.TOOK_IT"
    const val ACTION_STILL_WAITING = "io.github.dl4p1n.waypoint.action.STILL_WAITING"
    const val ACTION_DISMISSED = "io.github.dl4p1n.waypoint.action.DISMISSED"

    /** Got it on a calendar exam's or appointment's reminder: it just goes. */
    const val ACTION_CALENDAR_GOT_IT = "io.github.dl4p1n.waypoint.action.CALENDAR_GOT_IT"
    const val EXTRA_CALENDAR_GROUP = "calendar_group"

    private val buttons =
      mapOf(
        ACTION_DONE to CardButton.Done,
        ACTION_GOT_IT to CardButton.GotIt,
        ACTION_NOT_NOW to CardButton.NotNow,
        ACTION_MORE_TIME to CardButton.MoreTime,
        ACTION_SKIP to CardButton.Skip,
        ACTION_TOOK_IT to CardButton.TookIt,
        ACTION_STILL_WAITING to CardButton.StillWaiting,
      )

    fun actionFor(button: CardButton): String = buttons.entries.first { it.value == button }.key
  }
}

/**
 * Sets the alarm again whenever the system may have dropped or moved it: after the phone restarts, after the app is
 * updated, when the time or time zone changes, and when exact alarms or notifications are allowed or taken away.
 * Anything missed while the phone was off goes out now, and so does what was held while notifications were off
 * ([ReminderRound]).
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
      // Android 9 and up: all of Waypoint's notifications, or one category, turned on or off in Android's settings.
      "android.app.action.APP_BLOCK_STATE_CHANGED",
      "android.app.action.NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED",
    )
}
