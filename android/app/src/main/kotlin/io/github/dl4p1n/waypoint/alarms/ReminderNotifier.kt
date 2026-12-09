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
import io.github.dl4p1n.waypoint.core.cards.CardButton
import io.github.dl4p1n.waypoint.core.cards.CardRules
import io.github.dl4p1n.waypoint.core.session.SessionPrompt
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.cards.CardRef
import io.github.dl4p1n.waypoint.ui.card.ReminderCardActivity
import io.github.dl4p1n.waypoint.ui.session.SessionActivity
import java.time.LocalDateTime

/**
 * Shows reminders as notifications, one per item, so a reminder that comes back replaces the one before. Each is the
 * PC's reminder card: the kind over the title, and its buttons in the PC's order. A notification holds three buttons
 * at most, so it gets the first three, and tapping it opens the whole card. Swiping it away counts as closing the card
 * without an answer, so it comes back once.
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
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_ON_PC, ON_PC_CHANNEL, NotificationManager.IMPORTANCE_LOW).apply {
        description = "A quiet note when a reminder is showing on your PC instead."
      }
    )
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_SESSIONS, "Sessions", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "The check-in when two minutes are up after Try 2 minutes."
      }
    )
  }

  /** Whether notifications can be shown at all. On Android 13 and up the person has to allow them. */
  fun allowed(): Boolean =
    manager.areNotificationsEnabled() &&
      (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

  fun show(fired: List<FiredReminder>, now: LocalDateTime) {
    if (!allowed()) return
    for (reminder in fired) {
      val card = CardRef.of(reminder)
      val plan = CardRules.plan(reminder.item, card.message, card.followUp, card.dueOn, now.toLocalDate(), null, now)
      val builder =
        NotificationCompat.Builder(context, CHANNEL_REMINDERS)
          .setSmallIcon(R.drawable.ic_notification)
          .setSubText(plan.kind)
          .setContentTitle(plan.title)
          .setContentText(plan.detail.ifEmpty { null })
          .setCategory(NotificationCompat.CATEGORY_REMINDER)
          .setPriority(NotificationCompat.PRIORITY_HIGH)
          .setContentIntent(openCard(card))
          .setDeleteIntent(broadcast(ReminderReceiver.ACTION_DISMISSED, card, SLOT_DISMISSED))
          // The card that came back is the same reminder again, so it comes up quietly, as on the PC.
          .setSilent(card.cameBack)
      plan.notificationButtons.forEach { button -> builder.addAction(0, button.label, action(button, card)) }
      post(reminder.item.id, builder)
    }
  }

  /**
   * The silent notice for reminders the PC is showing (docs/sync-design.md 3): the title and "Showing on your PC.",
   * on a low channel. Done and Not now still work from it, and tapping it opens the whole card. If the PC lets the
   * reminder go unanswered, the reminder replaces this notice and rings.
   */
  fun showOnPc(fired: List<FiredReminder>, now: LocalDateTime) {
    if (!allowed()) return
    for (reminder in fired) {
      val card = CardRef.of(reminder)
      val plan = CardRules.plan(reminder.item, card.message, card.followUp, card.dueOn, now.toLocalDate(), null, now)
      val builder =
        NotificationCompat.Builder(context, CHANNEL_ON_PC)
          .setSmallIcon(R.drawable.ic_notification)
          .setSubText(plan.kind)
          .setContentTitle(plan.title)
          .setContentText(SHOWING_ON_PC)
          .setCategory(NotificationCompat.CATEGORY_REMINDER)
          .setPriority(NotificationCompat.PRIORITY_LOW)
          .setContentIntent(openCard(card))
          .setSilent(true)
      plan.buttons.filter { it == CardButton.Done || it == CardButton.NotNow }.forEach { button -> builder.addAction(0, button.label, action(button, card)) }
      post(reminder.item.id, builder)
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

  /** The check-in when two minutes are up. Tapping it opens the session card. */
  fun sessionPrompt(prompt: SessionPrompt) {
    if (!allowed()) return
    val open =
      PendingIntent.getActivity(
        context,
        SESSION_NOTIFICATION,
        SessionActivity.openIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    try {
      manager.notify(
        SESSION_NOTIFICATION,
        NotificationCompat.Builder(context, CHANNEL_SESSIONS)
          .setSmallIcon(R.drawable.ic_notification)
          .setContentTitle(prompt.headline)
          .setContentText(prompt.text)
          .setContentIntent(open)
          .setAutoCancel(true)
          .build(),
      )
    } catch (_: SecurityException) {
      // Notifications were turned off just now. The session card still says where things are.
    }
  }

  /**
   * Time to leave, or its heads-up 15 minutes before (docs/general-calendar-plan.md 2.7). [key] names the alert, so the
   * heads-up and Time to leave for one commitment share a notification and the second replaces the first.
   */
  fun leaveAlert(key: String, title: String, text: String) {
    if (!allowed()) return
    try {
      manager.notify(
        leaveNotification(key),
        NotificationCompat.Builder(context, CHANNEL_REMINDERS)
          .setSmallIcon(R.drawable.ic_notification)
          .setContentTitle(title)
          .setContentText(text)
          .setStyle(NotificationCompat.BigTextStyle().bigText(text))
          .setContentIntent(openApp())
          .setAutoCancel(true)
          .build(),
      )
    } catch (_: SecurityException) {
      // Notifications were turned off just now.
    }
  }

  /** One notification per commitment: below every item's id, and apart from the session check-in. */
  private fun leaveNotification(key: String): Int = -1 - (key.substringBeforeLast('/').hashCode() and 0x3FFFFFFF)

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

  private fun openCard(card: CardRef): PendingIntent =
    PendingIntent.getActivity(
      context,
      requestCode(card, SLOT_OPEN),
      // A fresh card each time, in its own task, so an older card or a screen opened from one never stands in for it.
      ReminderCardActivity.intent(context, card).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  /** Start opens the session card straight away, so it's an activity, not a broadcast. */
  private fun action(button: CardButton, card: CardRef): PendingIntent =
    when (button) {
      CardButton.Start ->
        PendingIntent.getActivity(
          context,
          requestCode(card, SLOT_START),
          SessionActivity.startFromCardIntent(context, card).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      else -> broadcast(ReminderReceiver.actionFor(button), card, button.ordinal + 1)
    }

  private fun broadcast(name: String, card: CardRef, slot: Int): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      requestCode(card, slot),
      CardIntents.put(Intent(context, ReminderReceiver::class.java).setAction(name), card),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun requestCode(card: CardRef, slot: Int) = (card.itemId * SLOTS + slot).toInt()

  companion object {
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_REPLIES = "replies"
    const val CHANNEL_SESSIONS = "sessions"
    const val CHANNEL_ON_PC = "on_pc"
    const val ON_PC_CHANNEL = "Reminders shown on your PC"
    const val SHOWING_ON_PC = "Showing on your PC."
    const val SESSION_NOTIFICATION = Int.MAX_VALUE - 1
    private const val REPLY_SHOWS_MILLIS = 5_000L
    private const val SLOTS = 10
    private const val SLOT_START = 7
    private const val SLOT_OPEN = 8
    private const val SLOT_DISMISSED = 9
  }
}

/** A card's reminder, carried in a notification's intents. */
object CardIntents {
  private const val ITEM = "item_id"
  private const val REMINDER = "reminder_id"
  private const val MESSAGE = "message"
  private const val FOLLOW_UP = "follow_up"
  private const val CAME_BACK = "came_back"
  private const val DUE_ON = "due_on"

  fun put(intent: Intent, card: CardRef): Intent =
    intent
      .putExtra(ITEM, card.itemId)
      .putExtra(REMINDER, card.reminderId ?: -1L)
      .putExtra(MESSAGE, card.message)
      .putExtra(FOLLOW_UP, card.followUp)
      .putExtra(CAME_BACK, card.cameBack)
      .putExtra(DUE_ON, card.dueOn?.toString())

  fun read(intent: Intent): CardRef? {
    val itemId = intent.getLongExtra(ITEM, -1).takeIf { it >= 0 } ?: return null
    return CardRef(
      itemId = itemId,
      reminderId = intent.getLongExtra(REMINDER, -1).takeIf { it >= 0 },
      message = intent.getStringExtra(MESSAGE),
      followUp = intent.getBooleanExtra(FOLLOW_UP, false),
      cameBack = intent.getBooleanExtra(CAME_BACK, false),
      dueOn = intent.getStringExtra(DUE_ON)?.let(java.time.LocalDate::parse),
    )
  }
}
