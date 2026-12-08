package io.github.dl4p1n.waypoint.alarms

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.ReminderCards
import io.github.dl4p1n.waypoint.data.FiredReminder
import java.time.LocalDate

/**
 * Shows reminders as notifications, one per item, so a reminder that comes back replaces the one before. Buttons
 * keep the PC's order: the main action, Done, then the one that brings it back later, Not now.
 */
class ReminderNotifier(private val context: Context) {
  private val manager = NotificationManagerCompat.from(context)

  init {
    val system = context.getSystemService(NotificationManager::class.java)
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
        description = "The reminders you set in To do."
      }
    )
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_REPLIES, "Replies", NotificationManager.IMPORTANCE_LOW).apply {
        description = "A short note after Done or Not now on a reminder."
      }
    )
  }

  /** Whether notifications can be shown at all. On Android 13 and up the person has to allow them. */
  fun allowed(): Boolean =
    manager.areNotificationsEnabled() &&
      (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

  fun show(fired: List<FiredReminder>, today: LocalDate) {
    if (!allowed()) return
    for (reminder in fired) {
      val item = reminder.item
      val card = ReminderCards.of(item, reminder.reminder, today)
      val builder =
        NotificationCompat.Builder(context, CHANNEL_REMINDERS)
          .setSmallIcon(R.drawable.ic_notification)
          .setContentTitle(card.title)
          .setContentText(card.detail.ifEmpty { null })
          .setCategory(NotificationCompat.CATEGORY_REMINDER)
          .setPriority(NotificationCompat.PRIORITY_HIGH)
          .setContentIntent(openApp())
          .setAutoCancel(true)
      if (card.hasDone) {
        builder.addAction(0, Messages.DONE, action(ReminderReceiver.ACTION_DONE, reminder, 1))
      }
      builder.addAction(0, Messages.NOT_NOW, action(ReminderReceiver.ACTION_NOT_NOW, reminder, 2))
      post(item.id, builder)
    }
  }

  /** Replaces a reminder with a quiet line saying what happened, which goes away on its own. */
  fun reply(itemId: Long, text: String) {
    if (!allowed()) return
    post(
      itemId,
      NotificationCompat.Builder(context, CHANNEL_REPLIES)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text)
        .setContentIntent(openApp())
        .setAutoCancel(true)
        .setSilent(true)
        .setTimeoutAfter(REPLY_SHOWS_MILLIS),
    )
  }

  fun cancel(itemIds: Collection<Long>) = itemIds.forEach { manager.cancel(it.toInt()) }

  private fun post(itemId: Long, builder: NotificationCompat.Builder) {
    try {
      manager.notify(itemId.toInt(), builder.build())
    } catch (_: SecurityException) {
      // Notifications were turned off between the check and now. The item is still on the list.
    }
  }

  private fun openApp(): PendingIntent =
    PendingIntent.getActivity(
      context,
      0,
      Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun action(name: String, fired: FiredReminder, slot: Int): PendingIntent {
    val intent =
      Intent(context, ReminderReceiver::class.java)
        .setAction(name)
        .putExtra(ReminderReceiver.EXTRA_ITEM, fired.item.id)
        .putExtra(ReminderReceiver.EXTRA_REMINDER, fired.reminder.id)
        .putExtra(ReminderReceiver.EXTRA_DUE_ON, fired.dueOn?.toString())
    return PendingIntent.getBroadcast(
      context,
      (fired.item.id * 4 + slot).toInt(),
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  companion object {
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_REPLIES = "replies"
    private const val REPLY_SHOWS_MILLIS = 5_000L
  }
}
