package io.github.dl4p1n.waypoint.alarms

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real alarms and notifications on the emulator, driven by a repository over an in-memory database. */
@RunWith(AndroidJUnit4::class)
class ReminderAlarmsTest {
  @get:Rule
  val notifications: GrantPermissionRule =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    else GrantPermissionRule.grant()

  private val context: Context = ApplicationProvider.getApplicationContext()
  /** Noon today, so nothing here depends on the time of day the tests happen to run at. */
  private val now: LocalDateTime = LocalDate.now().atTime(12, 0)
  private var clock: LocalDateTime = now
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var alarms: ReminderAlarms

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(context)
    repo = TodoRepository(db, Now { clock })
    alarms = ReminderAlarms(context) { repo.nextReminderAt() }
    repo.sync = alarms
  }

  @After
  fun close() {
    ReminderAlarms.fireIntent(context, PendingIntent.FLAG_NO_CREATE)?.let {
      context.getSystemService(android.app.AlarmManager::class.java).cancel(it)
      it.cancel()
    }
    context.getSystemService(NotificationManager::class.java).cancelAll()
    db.close()
  }

  private fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
  }

  private fun alarmIsSet() = ReminderAlarms.fireIntent(context, PendingIntent.FLAG_NO_CREATE) != null

  @Test
  fun adding_a_reminder_sets_an_alarm_for_it_with_the_system() = runTest {
    repo.add(Item(0, ItemKind.Reminder, "Made up call", now.toLocalDate().plusDays(1), now.toLocalTime()))

    assertEquals(now.plusDays(1), alarms.scheduled?.at)
    assertTrue(alarmIsSet())
    assertTrue(shell("dumpsys alarm").contains(ReminderReceiver.ACTION_FIRE))
  }

  @Test
  fun the_alarm_is_for_the_earliest_reminder() = runTest {
    repo.add(Item(0, ItemKind.Reminder, "Later", now.toLocalDate().plusDays(2), now.toLocalTime()))
    repo.add(Item(0, ItemKind.Reminder, "Sooner", now.toLocalDate().plusDays(1), now.toLocalTime()))

    assertEquals(now.plusDays(1), alarms.scheduled?.at)
  }

  @Test
  fun finishing_the_only_reminder_clears_the_alarm() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", now.toLocalDate().plusDays(1), now.toLocalTime()))
    assertTrue(alarmIsSet())

    repo.finish(item.id)

    assertNull(alarms.scheduled)
    assertFalse(alarmIsSet())
  }

  /**
   * Taking exact alarms away makes Android stop the app, test and all, so this only ever allows them: first it checks
   * the fallback while they're still off, as they are on a fresh install on Android 14 and up, then it allows them.
   */
  @Test
  fun without_exact_alarms_it_falls_back_and_with_them_it_rings_on_time() = runTest {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@runTest
    repo.add(Item(0, ItemKind.Reminder, "Made up call", now.toLocalDate().plusDays(1), now.toLocalTime()))

    if (!alarms.canRingOnTime()) {
      assertEquals(false, alarms.scheduled?.exact)
      assertTrue(alarmIsSet())
    }

    shell("appops set ${context.packageName} SCHEDULE_EXACT_ALARM allow")
    alarms.rearm()

    assertTrue(alarms.canRingOnTime())
    assertEquals(true, alarms.scheduled?.exact)
  }

  @Test
  fun a_due_reminder_shows_a_notification_with_done_then_not_now() = runTest {
    // These only post notifications. Without alarms, a reminder already due can't set one in the past, which the
    // system would fire into the app itself, where its own empty list would clear the alarm the other tests check.
    repo.sync = ReminderSync.None
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", now.toLocalDate(), now.toLocalTime().minusMinutes(1)))

    ReminderNotifier(context).show(repo.fireDue(), now)

    val shown = active(item.id)
    assertNotNull(shown)
    assertEquals("Made up call", shown!!.extras.getString(Notification.EXTRA_TITLE))
    assertEquals(listOf("Done", "Not now"), shown.actions.map { it.title.toString() })
    assertEquals("Reminder", shown.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertNotNull(shown.deleteIntent)
  }

  @Test
  fun an_exam_reminder_offers_start_more_time_and_skip_as_on_the_pc() = runTest {
    // These only post notifications. Without alarms, a reminder already due can't set one in the past, which the
    // system would fire into the app itself, where its own empty list would clear the alarm the other tests check.
    repo.sync = ReminderSync.None
    val exam = repo.add(Item(0, ItemKind.Exam, "Made up exam", now.toLocalDate().plusDays(1), now.toLocalTime().plusMinutes(30)))
    // Half an hour on, the day-before reminder is due.
    clock = now.plusMinutes(31)
    ReminderNotifier(context).show(repo.fireDue(), clock)

    val shown = active(exam.id)!!
    assertEquals(listOf("Start", "10 more minutes", "Skip"), shown.actions.map { it.title.toString() })
    assertEquals("Exam", shown.extras.getString(Notification.EXTRA_SUB_TEXT))
  }

  @Test
  fun a_task_reminder_is_the_pc_card_with_start_done_and_more_time_and_comes_back_when_swiped() = runTest {
    repo.sync = ReminderSync.None
    val task = repo.add(Item(0, ItemKind.Task, "Made up essay", now.toLocalDate(), now.toLocalTime().plusMinutes(1), remindBeforeMinutes = 0))
    clock = now.plusMinutes(1)

    ReminderNotifier(context).show(repo.fireDue(), clock)

    val shown = active(task.id)!!
    assertEquals("Task", shown.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertEquals(listOf("Start", "Done", "10 more minutes"), shown.actions.map { it.title.toString() })
    assertNotNull(shown.deleteIntent)
    assertNotNull(shown.contentIntent)
    assertFalse(shown.flags and Notification.FLAG_AUTO_CANCEL != 0)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      // Start opens the session card, the rest are answered in the background, and tapping opens the whole card.
      assertTrue(shown.actions[0].actionIntent.isActivity)
      assertTrue(shown.actions[1].actionIntent.isBroadcast)
      assertTrue(shown.actions[2].actionIntent.isBroadcast)
      assertTrue(shown.deleteIntent.isBroadcast)
      assertTrue(shown.contentIntent.isActivity)
    }
  }

  /** The item's notification once the system has it. Posting is handed to the system, so it can take a moment. */
  private fun active(itemId: Long): Notification? {
    val manager = context.getSystemService(NotificationManager::class.java)
    repeat(50) {
      manager.activeNotifications.firstOrNull { it.id == itemId.toInt() }?.let { return it.notification }
      Thread.sleep(100)
    }
    return null
  }
}
