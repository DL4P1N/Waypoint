package io.github.dl4p1n.waypoint.alarms

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.cards.CardLabels
import io.github.dl4p1n.waypoint.core.evening.EveningNotice
import io.github.dl4p1n.waypoint.data.evening.EveningNotices
import io.github.dl4p1n.waypoint.ui.session.SaveSpotActivity
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * Bedtime stages and the two summaries as notifications. Bedtime is gentle: an ordinary notification on its own
 * channel, never a full-screen one, nothing that locks, and Skip tonight on every stage. A stage replaces the one
 * before, so there's never a pile. Tapping one opens To do, where tonight's card is.
 */
class EveningNotifier(private val context: Context) : EveningNotices {
  private val manager = NotificationManagerCompat.from(context)

  init {
    val system = context.getSystemService(NotificationManager::class.java)
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_BEDTIME, "Bedtime", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "Gentle notes on the evening before an early class or shift."
      }
    )
    system.createNotificationChannel(
      NotificationChannel(CHANNEL_SUMMARIES, "Morning and Sunday summaries", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "What's on today, each morning, and the week ahead on Sunday."
      }
    )
    system.createNotificationChannel(
      NotificationChannel(ReminderNotifier.CHANNEL_ON_PC, ReminderNotifier.ON_PC_CHANNEL, NotificationManager.IMPORTANCE_LOW).apply {
        description = "A quiet note when a reminder is showing on your PC instead."
      }
    )
  }

  override fun stage(stage: EveningNotice.Stage, quiet: Boolean) {
    val builder =
      NotificationCompat.Builder(context, if (quiet) ReminderNotifier.CHANNEL_ON_PC else CHANNEL_BEDTIME)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(stage.headline)
        .setContentText(stage.text.lineSequence().first())
        .setStyle(NotificationCompat.BigTextStyle().bigText(stage.text))
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setPriority(if (quiet) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
        .setContentIntent(openApp())
        .setAutoCancel(true)
        .setSilent(quiet)
    stage.step?.let { builder.addAction(0, doneLabel(it), broadcast(EveningReceiver.ACTION_STEP_DONE, stage.morning, it, SLOT_STEP)) }
    if (stage.saveSpot) builder.addAction(0, CardLabels.SAVE_SPOT, saveSpot())
    if (stage.snoozes) builder.addAction(0, CardLabels.NOT_NOW, broadcast(EveningReceiver.ACTION_SNOOZE, stage.morning, null, SLOT_SNOOZE))
    builder.addAction(0, SKIP_TONIGHT, broadcast(EveningReceiver.ACTION_SKIP, stage.morning, null, SLOT_SKIP))
    post(BEDTIME_NOTIFICATION, builder)
  }

  override fun summary(summary: EveningNotice.Summary) {
    post(
      if (summary.week) WEEK_NOTIFICATION else BRIEFING_NOTIFICATION,
      NotificationCompat.Builder(context, CHANNEL_SUMMARIES)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(summary.title)
        .setContentText(summary.text.lineSequence().first())
        .setStyle(NotificationCompat.BigTextStyle().bigText(summary.text))
        .setContentIntent(openApp())
        .setAutoCancel(true),
    )
  }

  /** Replaces the bedtime stage with a quiet line saying what happened, which goes away on its own. */
  fun reply(text: String) {
    post(
      BEDTIME_NOTIFICATION,
      NotificationCompat.Builder(context, ReminderNotifier.CHANNEL_REPLIES)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text)
        .setContentIntent(openApp())
        .setAutoCancel(true)
        .setSilent(true)
        .setTimeoutAfter(REPLY_SHOWS_MILLIS),
    )
  }

  private fun post(id: Int, builder: NotificationCompat.Builder) {
    try {
      if (manager.areNotificationsEnabled()) manager.notify(id, builder.build())
    } catch (_: SecurityException) {
      // Notifications are off. Tonight's card on To do still shows the routine.
    }
  }

  private fun openApp(): PendingIntent =
    PendingIntent.getActivity(
      context,
      SLOT_OPEN,
      Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun saveSpot(): PendingIntent =
    PendingIntent.getActivity(
      context,
      SLOT_SAVE_SPOT,
      SaveSpotActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  private fun broadcast(action: String, morning: LocalDate, step: String?, slot: Int): PendingIntent =
    PendingIntent.getBroadcast(
      context,
      slot,
      Intent(context, EveningReceiver::class.java).setAction(action).putExtra(EveningReceiver.MORNING, morning.toString()).putExtra(EveningReceiver.STEP, step),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

  companion object {
    const val CHANNEL_BEDTIME = "bedtime"
    const val CHANNEL_SUMMARIES = "summaries"
    const val SKIP_TONIGHT = "Skip tonight"
    const val BEDTIME_NOTIFICATION = Int.MAX_VALUE - 10
    const val BRIEFING_NOTIFICATION = Int.MAX_VALUE - 11
    const val WEEK_NOTIFICATION = Int.MAX_VALUE - 12
    private const val REPLY_SHOWS_MILLIS = 5_000L
    private const val SLOT_OPEN = 1_000_001
    private const val SLOT_SAVE_SPOT = 1_000_002
    private const val SLOT_STEP = 1_000_003
    private const val SLOT_SNOOZE = 1_000_004
    private const val SLOT_SKIP = 1_000_005

    /** A wind-down step's button, as the PC's: "Done: Stretch". */
    fun doneLabel(step: String) = "Done: $step"
  }
}

/** A bedtime notification's buttons: Done on a wind-down step, Not now, and Skip tonight. Only this app can send these. */
class EveningReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    app.scope.launch {
      try {
        val morning = intent.getStringExtra(MORNING)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val reply =
          when (intent.action) {
            ACTION_STEP_DONE -> intent.getStringExtra(STEP)?.let { app.evening.markStep(it, true, morning) }
            ACTION_SNOOZE -> app.evening.snooze()
            ACTION_SKIP -> app.evening.skip(morning)
            else -> null
          } ?: return@launch
        app.eveningNotifier.reply(reply.text)
        app.alarms.rearm()
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_STEP_DONE = "io.github.dl4p1n.waypoint.action.BEDTIME_STEP_DONE"
    const val ACTION_SNOOZE = "io.github.dl4p1n.waypoint.action.BEDTIME_NOT_NOW"
    const val ACTION_SKIP = "io.github.dl4p1n.waypoint.action.BEDTIME_SKIP"
    const val MORNING = "morning"
    const val STEP = "step"
  }
}
