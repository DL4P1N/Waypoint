package io.github.dl4p1n.waypoint.evening

/**
 * The Bedtime reminders switch in Settings, on the PC and both phones, as the PC's BedtimeSwitch. It's a synced
 * preference of its own rather than a field of bedtime_choices, which an app from before the switch rewrites whole and
 * would drop it from. Off means no bedtime stage or snooze anywhere, and no wind-down list.
 */
object BedtimeSwitch {
  const val KEY = "bedtime_reminders"
  const val OFF_REPLY = "Bedtime reminders are off. Turn them on in Settings, Bedtime."
  private const val ON = "on"
  private const val OFF = "off"

  /** On until it's turned off, here or on another device. The PC writes off for a settings.json with no reminder times. */
  fun read(stored: String?): Boolean = stored != OFF

  fun write(on: Boolean): String = if (on) ON else OFF
}
