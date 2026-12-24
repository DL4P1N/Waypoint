package io.github.dl4p1n.waypoint.notify

/** Why nothing can show: skipped in Waypoint before the phone was ever asked, or turned off in the phone's own settings. */
enum class NotificationsOffReason { Skipped, Denied }

/**
 * What the iPhone app shows about notifications: Waypoint's own question ([ask]), or the line saying they're [off] with
 * the button that turns them on. Skip only means not now. It puts the question away, and the line takes its place for
 * as long as they're off.
 */
data class AskForNotifications(val ask: Boolean, val off: NotificationsOffReason?) {
  companion object {
    /** From what the phone says ([access]) and whether the question was [answered] in Waypoint, by Allow or by Skip. */
    fun of(access: NotificationAccess, answered: Boolean): AskForNotifications =
      when (access) {
        NotificationAccess.Allowed -> AskForNotifications(ask = false, off = null)
        NotificationAccess.Denied -> AskForNotifications(ask = false, off = NotificationsOffReason.Denied)
        // Skipped, or answered on an earlier iPhone whose backup this one was set up from: this phone was never asked.
        NotificationAccess.NotAsked -> AskForNotifications(ask = !answered, off = if (answered) NotificationsOffReason.Skipped else null)
      }

    /**
     * Whether the line's button asks with the phone's own question. Only a phone that already said no goes to its
     * settings: until it has asked, they have no switch for Waypoint.
     */
    fun asksThePhone(off: NotificationsOffReason?): Boolean = off != NotificationsOffReason.Denied
  }
}
