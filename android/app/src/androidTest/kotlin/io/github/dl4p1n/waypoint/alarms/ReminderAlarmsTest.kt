package io.github.dl4p1n.waypoint.alarms

import android.Manifest
import android.app.Notification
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
import io.github.dl4p1n.waypoint.data.inMemory
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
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

  private val notices = ActiveNotices(context)

  @Before
  fun open() {
    notices.clear()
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
    notices.clear()
    db.close()
  }

  private fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
  }

  /**
   * Whether the system has the alarm pending. Its PendingIntent stays made after the alarm is cleared, so this asks
   * the alarm service itself, reading only its list of pending alarms ("48 pending alarms:", each line under it
   * indented further), not the history of ones sent or removed after it.
   */
  private fun alarmIsSet(): Boolean {
    val lines = shell("dumpsys alarm").lines()
    val start = lines.indexOfFirst { it.trim().endsWith("pending alarms:") || it.trim().startsWith("Pending alarm batches:") }
    if (start < 0) return false
    val indent = lines[start].takeWhile { it == ' ' }.length
    val pending = lines.drop(start + 1).takeWhile { it.isBlank() || it.takeWhile { c -> c == ' ' }.length > indent }
    return pending.any { ReminderReceiver.ACTION_FIRE in it }
  }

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
    // The tests share the real app's process, and in a full run earlier tests leave reminders in the app's own
    // database, so the app may set the same system alarm for those. Only an alarm nobody asked for is wrong.
    val app = context as io.github.dl4p1n.waypoint.WaypointApp
    assertFalse(alarmIsSet() && app.alarms.scheduled == null)
  }

  @Test
  fun two_rearms_at_once_leave_the_alarm_for_the_one_that_read_last() = runBlocking {
    val later = now.plusDays(1)
    val reads = AtomicInteger()
    val firstReading = CompletableDeferred<Unit>()
    val letFirstFinish = CompletableDeferred<Unit>()
    // The first rearm reads "nothing waiting", then is held up; meanwhile a reminder is added and a second rearm reads
    // it. Whichever runs, the one that read last must have the last word.
    val racing =
      ReminderAlarms(context) {
        if (reads.incrementAndGet() == 1) {
          firstReading.complete(Unit)
          letFirstFinish.await()
          null
        } else {
          later
        }
      }

    val stale = launch(Dispatchers.Default) { racing.rearm() }
    firstReading.await()
    val fresh = launch(Dispatchers.Default) { racing.rearm() }
    // Without taking turns, the second one sets its alarm right here, and the first clears it after.
    withTimeoutOrNull(500) { fresh.join() }
    letFirstFinish.complete(Unit)
    stale.join()
    fresh.join()

    assertEquals(later, racing.scheduled?.at)
    assertTrue(alarmIsSet())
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
  private fun active(itemId: Long): Notification? = notices.shown(itemId)
}
