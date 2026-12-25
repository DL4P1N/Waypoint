package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.composeapp.notify.NotificationPermission
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.core.prefs.getBoolean
import io.github.dl4p1n.waypoint.notify.AskForNotifications
import io.github.dl4p1n.waypoint.notify.NotificationAccess
import io.github.dl4p1n.waypoint.notify.NotificationsOffReason
import io.github.dl4p1n.waypoint.notify.PhoneCategory
import io.github.dl4p1n.waypoint.notify.PhoneNotification
import io.github.dl4p1n.waypoint.notify.PhoneNotificationCenter
import io.github.dl4p1n.waypoint.notify.PhoneTimes
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.datetime.TimeZone
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSDateComponents
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.localTimeZone
import platform.Foundation.timeZoneForSecondsFromGMT
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationAction
import platform.UserNotifications.UNNotificationActionOptionForeground
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter

/**
 * The iPhone's notification center (UNUserNotificationCenter) as the shared NotificationRefill uses it. A notification
 * is set for its local wall time with a calendar trigger that has no time zone, so 9:00 stays 9:00 wherever the phone
 * is, as on Android; a calendar reminder or Time to leave is set for its exact moment ([PhoneNotification.exact]). Its id is the request's identifier, so setting it again replaces it; [PhoneNotification.extras]
 * go in userInfo, with the id, for the buttons.
 */
class IosNotificationCenter : PhoneNotificationCenter {
  private val center: UNUserNotificationCenter get() = UNUserNotificationCenter.currentNotificationCenter()

  override suspend fun access(): NotificationAccess =
    suspendCancellableCoroutine { done ->
      center.getNotificationSettingsWithCompletionHandler { settings ->
        val access =
          when (settings?.authorizationStatus) {
            UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional, UNAuthorizationStatusEphemeral -> NotificationAccess.Allowed
            UNAuthorizationStatusDenied -> NotificationAccess.Denied
            else -> NotificationAccess.NotAsked
          }
        done.resume(access)
      }
    }

  /** Asks the phone, which shows its own question once; [answered] hears whether they're allowed. */
  fun ask(answered: (Boolean) -> Unit) {
    center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { granted, _ -> answered(granted) }
  }

  override suspend fun pending(): List<String> =
    suspendCancellableCoroutine { done ->
      center.getPendingNotificationRequestsWithCompletionHandler { requests ->
        done.resume(requests.orEmpty().mapNotNull { (it as? UNNotificationRequest)?.identifier })
      }
    }

  override suspend fun delivered(): List<String> =
    suspendCancellableCoroutine { done ->
      center.getDeliveredNotificationsWithCompletionHandler { notifications ->
        done.resume(notifications.orEmpty().mapNotNull { (it as? UNNotification)?.request?.identifier })
      }
    }

  override suspend fun setCategories(categories: List<PhoneCategory>) {
    val made =
      categories.map { category ->
        UNNotificationCategory.categoryWithIdentifier(
          category.id,
          actions = category.actions.map { UNNotificationAction.actionWithIdentifier(it.id, title = it.title, options = if (it.opensApp) UNNotificationActionOptionForeground else NO_OPTIONS) },
          intentIdentifiers = emptyList<String>(),
          options = NO_OPTIONS,
        )
      }
    center.setNotificationCategories(made.toSet())
  }

  override suspend fun add(notification: PhoneNotification, now: Boolean): String? {
    val content = UNMutableNotificationContent()
    content.setTitle(notification.title)
    content.setBody(notification.body)
    notification.subtitle?.let { content.setSubtitle(it) }
    content.setSound(UNNotificationSound.defaultSound())
    notification.category?.let { content.setCategoryIdentifier(it) }
    // Grouped in the phone's list by where they're from (reminders, bedtime, the summaries), and one commitment's Time
    // to leave with its heads-up.
    content.setThreadIdentifier(notification.thread)
    content.setUserInfo(userInfo(notification))
    val trigger = if (now) null else UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(components(notification), repeats = false)
    val request = UNNotificationRequest.requestWithIdentifier(notification.id, content, trigger)
    return suspendCancellableCoroutine { done -> center.addNotificationRequest(request) { error -> done.resume(error?.localizedDescription) } }
  }

  override suspend fun remove(ids: List<String>) {
    center.removePendingNotificationRequestsWithIdentifiers(ids)
  }

  override suspend fun removeDelivered(ids: List<String>) {
    center.removeDeliveredNotificationsWithIdentifiers(ids)
  }

  companion object {
    /** No options: a button runs in the background, with no unlock, and isn't destructive. One that opens the app has Foreground instead. */
    private const val NO_OPTIONS: ULong = 0uL

    /** Where the id is kept in userInfo, beside the extras. */
    const val ID = "id"

    private fun userInfo(notification: PhoneNotification): Map<Any?, Any?> {
      val info = HashMap<Any?, Any?>()
      for ((key, value) in notification.extras) info[key] = value
      info[ID] = notification.id
      return info
    }

    /** Back from userInfo: the extras as text. */
    fun extras(userInfo: Map<Any?, *>): Map<String, String> =
      userInfo.entries.mapNotNull { (key, value) -> if (key is String && value is String) key to value else null }.toMap()

    /**
     * When it goes off ([PhoneTimes.trigger]). A calendar reminder or Time to leave is for one moment: its UTC wall time,
     * with the zone set to UTC, so a change of time zone or the hour the clocks go back doesn't move it. The rest are a
     * local wall time in whatever zone the phone is in then, so they go off at that time wherever the phone is; one
     * the clocks skip here in spring would never come, so it's moved just past the change first
     * ([PhoneTimes.firesAt]).
     *
     * Both carry the Gregorian calendar, which the year, month and day are in. With none set the phone reads them in
     * its own calendar, and on one set to the Buddhist or Japanese calendar "2026" is a year long past, so a To do,
     * dose or bedtime notification would never come.
     */
    private fun components(notification: PhoneNotification): NSDateComponents {
      val trigger = PhoneTimes.trigger(notification, TimeZone.currentSystemDefault())
      val at = trigger.at
      val parts = NSDateComponents()
      val utc = if (trigger.utc) NSTimeZone.timeZoneForSecondsFromGMT(0) else null
      NSCalendar.calendarWithIdentifier(NSCalendarIdentifierGregorian)?.let { calendar ->
        // A new calendar keeps the zone the phone was in when it was made; the local zone follows the phone.
        calendar.setTimeZone(utc ?: NSTimeZone.localTimeZone)
        parts.setCalendar(calendar)
      }
      if (utc != null) parts.setTimeZone(utc)
      parts.setYear(at.year.toLong())
      parts.setMonth((at.month.ordinal + 1).toLong())
      parts.setDay(at.day.toLong())
      parts.setHour(at.hour.toLong())
      parts.setMinute(at.minute.toLong())
      parts.setSecond(at.second.toLong())
      return parts
    }
  }
}

/**
 * The question about notifications, and the line for as long as they're off ([AskForNotifications] says which). Allow
 * hands over to the phone's own question. Skip only puts the question away: the line's button still asks. Each answer
 * the phone gives sets the notifications again ([answered]).
 */
class IosNotificationPermission(
  private val center: IosNotificationCenter,
  private val prefs: KeyValues,
  private val scope: CoroutineScope,
  private val answered: () -> Unit,
) : NotificationPermission {
  private val ask = MutableStateFlow(false)
  override val shouldAsk: StateFlow<Boolean> = ask.asStateFlow()
  private val offFor = MutableStateFlow<NotificationsOffReason?>(null)
  override val off: StateFlow<NotificationsOffReason?> = offFor.asStateFlow()

  /** Looks again, as the app opens and comes back (the phone's Settings may have changed). */
  suspend fun check() {
    val access = center.access()
    val shown = AskForNotifications.of(access, prefs.getBoolean(ANSWERED, false))
    ask.value = shown.ask
    offFor.value = shown.off
  }

  override fun allow() {
    prefs.putBoolean(ANSWERED, true)
    ask.value = false
    center.ask {
      scope.launch {
        check()
        answered()
      }
    }
  }

  override fun skip() {
    prefs.putBoolean(ANSWERED, true)
    ask.value = false
    offFor.value = NotificationsOffReason.Skipped
  }

  override fun turnOn() {
    if (AskForNotifications.asksThePhone(offFor.value)) return allow()
    val settings = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
    UIApplication.sharedApplication.openURL(settings, options = emptyMap<Any?, Any>(), completionHandler = null)
  }

  companion object {
    const val ANSWERED = "notifications_answered"
  }
}
