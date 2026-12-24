package io.github.dl4p1n.waypoint.notify

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AskForNotificationsTest {
  @Test
  fun a_new_phone_is_asked_and_isnt_told_theyre_off_yet() {
    assertEquals(AskForNotifications(ask = true, off = null), AskForNotifications.of(NotificationAccess.NotAsked, answered = false))
  }

  @Test
  fun after_skip_the_line_stays_and_its_button_asks_the_phone() {
    val skipped = AskForNotifications.of(NotificationAccess.NotAsked, answered = true)

    assertEquals(AskForNotifications(ask = false, off = NotificationsOffReason.Skipped), skipped)
    assertTrue(AskForNotifications.asksThePhone(skipped.off))
  }

  @Test
  fun once_the_phone_said_no_the_button_opens_its_settings() {
    for (answered in listOf(true, false)) {
      val denied = AskForNotifications.of(NotificationAccess.Denied, answered)
      assertEquals(AskForNotifications(ask = false, off = NotificationsOffReason.Denied), denied)
      assertFalse(AskForNotifications.asksThePhone(denied.off))
    }
  }

  @Test
  fun nothing_is_said_once_theyre_on() {
    for (answered in listOf(true, false)) assertEquals(AskForNotifications(ask = false, off = null), AskForNotifications.of(NotificationAccess.Allowed, answered))
  }
}
