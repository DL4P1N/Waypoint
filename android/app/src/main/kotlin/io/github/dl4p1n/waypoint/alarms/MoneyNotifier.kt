package io.github.dl4p1n.waypoint.alarms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.notify.MoneyCards
import io.github.dl4p1n.waypoint.notify.MoneyNotifications
import io.github.dl4p1n.waypoint.notify.PhoneAction
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneNotification
import kotlinx.coroutines.launch

/**
 * The budget's notifications ([io.github.dl4p1n.waypoint.notify.MoneyNotices]), on a channel of their own, each under
 * its id as the tag, so one that's answered on any device can be found and taken away. A tap opens Budget where it's
 * about. What a locked screen shows is the phone's own choice, as for every other Waypoint notification.
 */
class MoneyNotifier(private val context: Context) : MoneyCards {
  private val manager = NotificationManagerCompat.from(context)
  private val system = context.getSystemService(NotificationManager::class.java)

  init {
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_BUDGET, "Budget", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "When a waiting purchase is ready to decide on, when payment app money comes in, and before your pay calendar runs out."
      }
    )
  }

  override fun allowed(): Boolean = manager.areNotificationsEnabled()

  override fun shown(): List<String> = system.activeNotifications.mapNotNull { it.tag }.filter(MoneyNotifications::isMoney)

  override fun show(notification: PhoneNotification, quiet: Boolean) {
    val builder =
      NotificationCompat.Builder(context, if (quiet) ReminderNotifier.CHANNEL_ON_PC else CHANNEL_BUDGET)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(notification.title)
        .setContentText(notification.body.lineSequence().first())
        .setStyle(NotificationCompat.BigTextStyle().bigText(notification.body))
        .setPriority(if (quiet) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
        .setContentIntent(openBudget(notification))
        .setAutoCancel(true)
        .setSilent(quiet)
    if (notification.category == PhoneActions.WAIT) PhoneActions.waitButtons.forEach { builder.addAction(0, it.title, button(notification.id, it)) }
    post(notification.id, builder)
  }

  override fun clear(ids: List<String>) = ids.forEach { manager.cancel(it, NOTIFICATION) }

  /** Replaces a notification with a quiet line saying what happened, which goes away on its own. */
  fun reply(id: String, text: String) {
    post(
      // Not one of the budget's ids, so the check after the answer leaves it up.
      REPLY_TAG + id,
      NotificationCompat.Builder(context, ReminderNotifier.CHANNEL_REPLIES)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text)
        .setAutoCancel(true)
        .setSilent(true)
        .setTimeoutAfter(REPLY_SHOWS_MILLIS),
    )
    clear(listOf(id))
  }

  private fun post(tag: String, builder: NotificationCompat.Builder) {
    try {
      if (allowed()) manager.notify(tag, NOTIFICATION, builder.build())
    } catch (_: SecurityException) {
      // Notifications were turned off just now. Budget still asks.
    }
  }

  private fun openBudget(notification: PhoneNotification): PendingIntent =
    PendingIntent.getActivity(
      context,
      0,
      MainActivity.budgetIntent(context, notification.extras[PhoneActions.SECTION])
        .setData(address(notification.id))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun button(id: String, action: PhoneAction): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      0,
      Intent(context, MoneyReceiver::class.java).setAction(action.id).setData(address(id)).putExtra(MoneyReceiver.ID, id),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  /** Tells one notification's intents from another's, which extras alone don't. */
  private fun address(id: String): Uri = Uri.fromParts("waypoint-budget", id, null)

  companion object {
    const val CHANNEL_BUDGET = "budget"
    const val NOTIFICATION = 1
    private const val REPLY_TAG = "reply:"
    private const val REPLY_SHOWS_MILLIS = 5_000L
  }
}

/** Bought it and Let it go on a waiting purchase. Only this app can send these. */
class MoneyReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val id = intent.getStringExtra(ID) ?: return
    val action = intent.action ?: return
    val pending = goAsync()
    app.scope.launch {
      try {
        app.moneyNotices.answer(action, id)?.let { app.moneyNotifier.reply(id, it) }
        app.alarms.rearm()
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ID = "id"
  }
}
