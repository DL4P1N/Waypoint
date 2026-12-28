package io.github.dl4p1n.waypoint.alarms

import android.app.Notification
import android.app.NotificationManager
import android.content.Context

/**
 * The notices Android is showing for the app, for tests. Android posts and cancels on its own thread after notify()
 * and cancel() return, so what it shows catches up a moment later: these wait for it instead of reading too soon.
 *
 * Every test here posts for item 1. A notice left from the test before would make the next post an update, and
 * Android drops updates that come faster than five a second. So each test starts and ends with none showing.
 */
class ActiveNotices(context: Context) {
  private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)

  /** The notice for [itemId] once Android shows one that [matches], or null if it never does. */
  fun shown(itemId: Long, matches: (Notification) -> Boolean = { true }): Notification? =
    until { manager.activeNotifications.firstOrNull { it.id == itemId.toInt() }?.notification?.takeIf(matches) }

  /** Whether Android stops showing a notice for [itemId]. */
  fun gone(itemId: Long): Boolean = until { manager.activeNotifications.none { it.id == itemId.toInt() }.takeIf { it } } == true

  /** Cancels every notice and waits until Android shows none. */
  fun clear() {
    manager.cancelAll()
    check(until { manager.activeNotifications.isEmpty().takeIf { it } } == true) { "Android still shows a notice after cancelAll" }
  }

  /** Checks again until [read] gives something. The limit is only so a broken test fails rather than hangs. */
  private fun <T> until(read: () -> T?): T? {
    val until = System.nanoTime() + LIMIT_NANOS
    while (true) {
      read()?.let { return it }
      if (System.nanoTime() > until) return null
      Thread.sleep(10)
    }
  }

  companion object {
    private const val LIMIT_NANOS = 10_000_000_000L

    /**
     * Android drops an update to a notice that comes within its limit of five a second per app. A test that replaces
     * a notice it just posted waits this long first, as a reminder replacing its quiet notice always does.
     */
    const val UPDATE_GAP_MILLIS = 300L
  }
}
