package io.github.dl4p1n.waypoint.ui.setup

import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.alarms.ReminderNotifier
import io.github.dl4p1n.waypoint.notify.NotificationsOffWords
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.home.HomeContent
import io.github.dl4p1n.waypoint.ui.home.HomeUi
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Home and Settings say when reminders can't show, for as long as that's so. */
@RunWith(AndroidJUnit4::class)
class NotificationsOffNoteTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun home_says_notifications_are_off_and_stops_once_theyre_on() {
    var off by mutableStateOf<NotificationsOffState?>(NotificationsOffState.All)
    var opened = 0
    compose.setContent {
      WaypointTheme { HomeContent(HomeUi(loaded = true), nav = null, notices = { AppearWith(off) { NotificationsOffLine(it, onOpen = { opened++ }) } }) }
    }
    compose.onNodeWithTag(NotificationsOffTags.NOTE).assertTextEquals(NotificationsOffWords.OFF)
    compose.onNodeWithTag(NotificationsOffTags.OPEN).performClick()
    assertEquals(1, opened)

    off = NotificationsOffState.Reminders
    compose.waitForIdle()
    compose.onNodeWithTag(NotificationsOffTags.NOTE).assertTextEquals(NotificationsOffWords.REMINDERS_OFF)

    off = null
    compose.waitForIdle()
    compose.onNodeWithTag(NotificationsOffTags.NOTE).assertDoesNotExist()
  }

  @Test
  fun the_channel_the_button_opens_is_the_one_cards_go_on() {
    val context: Context = ApplicationProvider.getApplicationContext()
    val system = context.getSystemService(NotificationManager::class.java)
    for (sound in listOf(true, false)) assertNotNull(system.getNotificationChannel(ReminderNotifier(context, soundOn = { sound }).remindersChannel))
    assertEquals(ReminderNotifier.CHANNEL_REMINDERS_QUIET, ReminderNotifier(context, soundOn = { false }).remindersChannel)
  }
}
