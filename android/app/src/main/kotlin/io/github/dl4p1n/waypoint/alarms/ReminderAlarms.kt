package io.github.dl4p1n.waypoint.alarms

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.dl4p1n.waypoint.data.ReminderSync
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The alarm that's set, and whether it rings right on time or whenever the phone next wakes up nearby. */
data class ScheduledAlarm(val at: LocalDateTime, val exact: Boolean)

/**
 * Keeps one alarm set, for the earliest reminder still to come, or the earliest check a reminder card, a session or a
 * reminder showing on the PC has waiting. When it goes off, everything that's due is sent (see WaypointApp.catchUp)
 * and the alarm is set again.
 *
 * It uses setExactAndAllowWhileIdle rather than setAlarmClock. Both ring on time through Doze, but setAlarmClock is
 * meant for alarm clocks: it puts an alarm icon in the status bar and shows each reminder as the "next alarm" on the
 * lock screen and in quick settings, which is more noise than a to-do reminder should make. When exact alarms aren't
 * allowed, it falls back to setAndAllowWhileIdle, which may come a few minutes late.
 *
 * Reminder times are kept as wall-clock times, so after the time zone changes a 9:00 reminder still rings at 9:00
 * where the phone is now.
 */
class ReminderAlarms(
  private val context: Context,
  private val onCleared: (Collection<Long>) -> Unit = {},
  private val nextReminder: suspend () -> LocalDateTime?,
) : ReminderSync {
  private val alarms = context.getSystemService(AlarmManager::class.java)
  private val notifier by lazy { ReminderNotifier(context) }

  /** The alarm set last, or null when nothing is waiting. Kept for tests and for saying when exact alarms are off. */
  @Volatile
  var scheduled: ScheduledAlarm? = null
    private set

  /** Whether alarms can ring right on time. Before Android 12 they always can. */
  fun canRingOnTime(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

  /**
   * Sets the one alarm for what's next, or clears it. One at a time: two that overlapped could each read what's next,
   * then set and clear in the wrong order, so the one that read an older answer had the last word.
   */
  override suspend fun rearm() = settingOne.withLock { rearmNow() }

  private suspend fun rearmNow() {
    val next = nextReminder()
    // The PendingIntent itself is never cancelled: it's the one every rearm sets, and a cancelled one set as an alarm
    // never rings.
    val intent = fireIntent(context)!!
    if (next == null) {
      alarms.cancel(intent)
      scheduled = null
      return
    }

    val millis = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val exact =
      canRingOnTime() &&
        try {
          alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, intent)
          true
        } catch (_: SecurityException) {
          false
        }
    if (!exact) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, intent)
    scheduled = ScheduledAlarm(next, exact)
  }

  override fun clear(itemIds: Collection<Long>) {
    notifier.cancel(itemIds)
    onCleared(itemIds)
  }

  companion object {
    /** There's one alarm on the phone, so every rearm, from any instance, takes its turn. */
    private val settingOne = Mutex()

    /** The one alarm's intent. Setting it again replaces the one before. */
    fun fireIntent(context: Context, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT): PendingIntent? =
      PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_FIRE),
        flags or PendingIntent.FLAG_IMMUTABLE,
      )
  }
}
