package io.github.dl4p1n.waypoint.alarms

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.sync.MemoryBox
import io.github.dl4p1n.waypoint.sync.MemoryStore
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The hand-off's notifications on the emulator: an unpaired phone rings exactly as before, and the quiet notice. */
@RunWith(AndroidJUnit4::class)
class HandOffNoticeTest {
  @get:Rule
  val notifications: GrantPermissionRule =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    else GrantPermissionRule.grant()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val now: LocalDateTime = LocalDate.now().atTime(12, 0)
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var dir: File
  private val opened = AtomicInteger()
  private val notifier by lazy { ReminderNotifier(context) }

  @Before
  fun open() {
    active.clear()
    db = WaypointDatabase.inMemory(context)
    repo = TodoRepository(db, Now { now })
    dir = File(context.cacheDir, "hand-off-" + UUID.randomUUID()).apply { mkdirs() }
  }

  @After
  fun close() {
    active.clear()
    db.close()
    dir.deleteRecursively()
  }

  private val active = ActiveNotices(context)

  /** The app's notices, over the real notifier, as WaypointApp builds them. */
  private val notices =
    object : HandOffNotices {
      override suspend fun ring(fired: List<FiredReminder>, now: LocalDateTime) = notifier.show(fired, now)

      override suspend fun quiet(fired: List<FiredReminder>, now: LocalDateTime) = notifier.showOnPc(fired, now)

      override suspend fun clear(itemIds: Collection<Long>) = notifier.cancel(itemIds)
    }

  /** The real link over a sync engine whose identity was never paired, with a connector that counts. */
  private fun unpairedLink(): HandOffLink {
    val engine =
      SyncEngine(
        identity = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), MemoryBox()),
        data =
          object : SyncData {
            override val store = MemoryStore()

            override suspend fun turnOn(now: kotlin.time.Instant) = Unit

            override suspend fun clockDevice(): String? = null
          },
        connector = { _, _, _ ->
          opened.incrementAndGet()
          error("An unpaired phone makes no socket")
        },
        finder = { error("An unpaired phone never looks for the PC") },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { kotlin.time.Clock.System.now() },
        phoneName = { "Test phone" },
        app = "1.0",
      )
    return object : HandOffLink {
      override suspend fun paired() = engine.pairState() == io.github.dl4p1n.waypoint.sync.engine.PairState.PAIRED

      override suspend fun record(itemId: Long) = error("An unpaired phone reads no record")

      override suspend fun ring(reminders: List<io.github.dl4p1n.waypoint.sync.engine.SyncMessages.Ringing>) = engine.ring(reminders)

      override suspend fun check(pc: String, reminders: List<io.github.dl4p1n.waypoint.sync.engine.RingReminder>) = engine.check(pc, reminders)
    }
  }

  @Test
  fun an_unpaired_phone_rings_exactly_as_before() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up call", now.toLocalDate(), now.toLocalTime().minusMinutes(1)))
    val store = FileHandOffStore(File(dir, "reminder-handoff.json"))
    val handOff = ReminderHandOff(unpairedLink(), notices, store, openItem = { null })

    handOff.deliver(repo.fireDue(), now)

    val shown = active.shown(item.id)
    assertNotNull(shown)
    assertEquals(ReminderNotifier.CHANNEL_REMINDERS, shown!!.channelId)
    assertEquals("Made up call", shown.extras.getString(Notification.EXTRA_TITLE))
    assertEquals(listOf("Done", "Not now"), shown.actions.map { it.title.toString() })
    assertNotNull(shown.deleteIntent)
    assertEquals(0, opened.get())
    assertFalse(File(dir, "reminder-handoff.json").exists())
    assertEquals(null, handOff.nextCheckAt())
  }

  @Test
  fun the_quiet_notice_says_the_pc_has_it_and_keeps_done_and_not_now() = runTest {
    val item = repo.add(Item(0, ItemKind.Reminder, "Made up essay", now.toLocalDate(), now.toLocalTime().minusMinutes(1)))
    val fired = repo.fireDue()

    notifier.showOnPc(fired, now)

    val shown = active.shown(item.id)!!
    assertEquals(ReminderNotifier.CHANNEL_ON_PC, shown.channelId)
    assertEquals("Made up essay", shown.extras.getString(Notification.EXTRA_TITLE))
    assertEquals("Showing on your PC.", shown.extras.getString(Notification.EXTRA_TEXT))
    assertEquals(listOf("Done", "Not now"), shown.actions.map { it.title.toString() })
    assertTrue(shown.deleteIntent == null)
    val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(ReminderNotifier.CHANNEL_ON_PC)
    assertEquals("Reminders shown on your PC", channel.name.toString())
    assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    // Ringing it later replaces the quiet notice with the reminder itself. Later, as it always is in the app: Android
    // drops an update that comes too soon after the last post.
    Thread.sleep(ActiveNotices.UPDATE_GAP_MILLIS)
    notifier.show(fired, now)
    assertEquals(ReminderNotifier.CHANNEL_REMINDERS, active.shown(item.id) { it.channelId == ReminderNotifier.CHANNEL_REMINDERS }?.channelId)
  }

  @Test
  fun a_dose_card_goes_once_its_day_is_taken_and_one_still_to_answer_stays() = runTest {
    val doses = DoseRepository(db, Now { now })
    val today = now.toLocalDate()
    val daily = Recurrence(RecurrenceUnit.Day)
    val taken = repo.add(Item(0, ItemKind.Reminder, "Made up pill", today, now.toLocalTime().minusMinutes(1), recurrence = daily))
    val waiting = repo.add(Item(0, ItemKind.Reminder, "Made up drops", today, now.toLocalTime().minusMinutes(1), recurrence = daily))
    val plain = repo.add(Item(0, ItemKind.Reminder, "Made up call", today, now.toLocalTime().minusMinutes(1)))
    doses.setDose(taken.id, true)
    doses.setDose(waiting.id, true)
    fun card(item: Item, dose: Boolean) = FiredReminder(item.copy(dose = dose), StoredReminder(0, item.id, now.minusMinutes(1)), today)

    // One rang here and one is showing on the PC: both carry the day they're for, and a plain reminder carries none.
    notifier.show(listOf(card(taken, true), card(plain, false)), now)
    notifier.showOnPc(listOf(card(waiting, true)), now)
    assertNotNull(active.shown(taken.id))
    assertNotNull(active.shown(waiting.id))
    assertNotNull(active.shown(plain.id))
    assertEquals(mapOf(taken.id to today, waiting.id to today), notifier.doseCards())

    // Took it somewhere else, as a sync or To do's row leaves it: only that dose's card goes.
    assertTrue(doses.take(taken.id)!!.recorded)
    val handOff =
      ReminderHandOff(unpairedLink(), notices, FileHandOffStore(File(dir, "reminder-handoff.json")), openItem = { null }, settled = { id, day -> doses.cardSettled(id, day) })
    assertEquals(setOf(taken.id), handOff.dropSettled(notifier.doseCards()))
    assertTrue(active.gone(taken.id))
    assertEquals(mapOf(waiting.id to today), notifier.doseCards())
    assertNotNull(active.shown(plain.id))
    assertEquals(0, opened.get())
  }
}
