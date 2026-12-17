package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.BedtimeRoutine
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * Setting the phone's notifications ahead, on the shared database as the iPhone opens it, with a stand-in for the
 * iPhone's notification center. Made-up hours from home (no commute) and a made-up reminder. Dec 7 2026 is a Monday;
 * the Tuesday shift at 8:00 puts bed at 11:15 PM on Monday.
 */
class NotificationRefillTest {
  // After the morning briefing's hours (until 2 PM), so nothing is due when the tests start.
  private var now = LocalDateTime(2026, 12, 7, 14, 30)
  private val morning = LocalDate(2026, 12, 8)

  @Test
  fun nothing_is_set_until_notifications_are_allowed_then_everything_is() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val before = refill.refill()
    assertEquals(NotificationAccess.NotAsked, before.access)
    // The reminder, seven stages and two briefings, planned but not set.
    assertEquals(1, before.todo)
    assertEquals(9, before.evening)
    assertEquals(0, before.set)
    assertTrue(center.pending.isEmpty())

    center.access = NotificationAccess.Allowed
    val after = refill.refill()
    assertEquals(10, after.set)
    assertEquals(10, after.pending)
    val row = db.reminders().forItem(dentist).single()
    assertEquals("todo:${row.id}", center.pending().first())
    assertEquals(LocalDateTime(2026, 12, 7, 15, 0), center.pending.getValue("todo:${row.id}").at)
    assertTrue(center.categories.any { it.id == PhoneActions.BEDTIME_BED })
    // Set again, the same ids replace the ones there: nothing doubles.
    assertEquals(10, refill.refill().pending)
  }

  @Test
  fun what_went_out_is_not_sent_again() = withRefill { db, center, refill, store ->
    fill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()

    // The heads-up went out at 9:45 and is still in the phone's list.
    now = LocalDateTime(2026, 12, 7, 21, 50)
    assertEquals(0, refill.refill().shownNow)
    assertTrue("bedtime:$morning:HeadsUp" in center.delivered)
    assertTrue(store.local.wasSent(morning, BedtimeTask.HeadsUp))

    // The evening step went out at 10:00 and was swiped away: past, and no longer waiting, so it was sent.
    now = LocalDateTime(2026, 12, 7, 22, 5)
    center.tick()
    center.delivered.clear()
    assertEquals(0, refill.refill().shownNow)
    assertTrue(store.local.wasSent(morning, BedtimeTask.EveningStep))
    assertTrue(center.shown.isEmpty())
    assertEquals(5, center.pending().count { it.startsWith("bedtime:") })
  }

  @Test
  fun what_is_due_now_and_was_never_set_is_shown_at_once() = withRefill { db, center, refill, _ ->
    fill(db)
    center.access = NotificationAccess.Allowed
    // Allowed only now, during the wind-down: the latest stage due goes out straight away, once.
    now = LocalDateTime(2026, 12, 7, 22, 31)
    assertEquals(1, refill.refill().shownNow)
    assertEquals("bedtime:$morning:Routine", center.shown.single().id)
    assertEquals(PhoneActions.BEDTIME, center.shown.single().category)
    // Its buttons were there before it went out.
    assertTrue(PhoneActions.BEDTIME in center.categoriesWhenShown.single())
    assertEquals(0, refill.refill().shownNow)
  }

  @Test
  fun the_buttons_do_what_android_does() = withRefill { db, center, refill, store ->
    val dentist = fill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()

    // Not now on the reminder: back once, in 10 minutes, under the same id, as the follow-up with no Not now.
    now = LocalDateTime(2026, 12, 7, 15, 0)
    val row = db.reminders().forItem(dentist).single()
    center.tick()
    assertEquals("Back in 10 minutes: Made-up dentist", refill.answer(PhoneActions.TODO_NOT_NOW, "todo:${row.id}", mapOf(PhoneActions.ITEM to "$dentist", PhoneActions.REMINDER to "${row.id}")))
    assertEquals(LocalDateTime(2026, 12, 7, 15, 10), center.pending.getValue("todo:${row.id}").at)
    assertTrue(db.reminders().forItem(dentist).single().followUp)
    assertEquals(PhoneActions.TODO_ONCE, center.pending.getValue("todo:${row.id}").category)
    assertTrue(center.categories.single { it.id == PhoneActions.TODO_ONCE }.actions.none { it.id == PhoneActions.TODO_NOT_NOW })

    // Done on it: To do's Done, and nothing more is set for it.
    assertEquals("Done: Made-up dentist", refill.answer(PhoneActions.TODO_DONE, "todo:${row.id}", mapOf(PhoneActions.ITEM to "$dentist")))
    assertTrue(db.items().find(dentist)!!.done)
    assertTrue(center.pending.keys.none { it.startsWith("todo:") })

    // Done: <step> checks it off tonight's list.
    now = LocalDateTime(2026, 12, 7, 22, 0)
    refill.answer(PhoneActions.BEDTIME_DONE, "bedtime:$morning:EveningStep", mapOf(PhoneActions.MORNING to "$morning", PhoneActions.STEP to "Evening step"))
    assertEquals(setOf("Evening step"), store.marks(morning))

    // Not now on the bedtime stage comes back once, and an old snooze still in the list doesn't cancel it.
    now = LocalDateTime(2026, 12, 7, 23, 16)
    assertEquals("Bedtime reminder back in 15 minutes.", refill.answer(PhoneActions.BEDTIME_NOT_NOW, "bedtime:$morning:Bed", mapOf(PhoneActions.MORNING to "$morning")))
    center.delivered += "bedtime:snooze"
    refill.refill()
    assertNotNull(store.local.snoozedUntil)
    assertEquals(LocalDateTime(2026, 12, 7, 23, 31), center.pending.getValue("bedtime:snooze").at)

    // Skip tonight: nothing more tonight.
    assertEquals(BedtimeRoutine.SKIPPED, refill.answer(PhoneActions.BEDTIME_SKIP, "bedtime:snooze", mapOf(PhoneActions.MORNING to "$morning")))
    assertTrue(center.pending.keys.none { it.startsWith("bedtime:") })
  }

  @Test
  fun a_long_list_ends_with_a_note_to_open_waypoint() = withRefill { db, center, refill, _ ->
    fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 5))
    for (hour in 13..23) db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T$hour:00:00"))
    center.access = NotificationAccess.Allowed
    val report = refill.refill()
    assertTrue(report.cut)
    assertEquals(64, report.pending)
    assertEquals(NotificationSchedule.MORE_TEXT, center.pending.values.maxBy { it.at }.body)
  }

  @Test
  fun reminders_of_an_item_done_or_deleted_leave_the_phones_list() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val dentistRow = db.reminders().forItem(dentist).single().id
    val choresRow = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()

    // By 3:20 the dentist's card and two of the chores' went out, and stay in the phone's list while they're open.
    now = LocalDateTime(2026, 12, 7, 15, 20)
    refill.refill()
    assertEquals(listOf("todo:$choresRow", "todo:$dentistRow", "todo:$choresRow:1"), center.delivered.filter { it.startsWith("todo:") })
    assertTrue(center.removedDelivered.isEmpty())

    // Done in To do: every card of the chores goes, the dentist's stays.
    TodoStore(db) { now }.finish(chores)
    refill.refill()
    assertEquals(listOf("todo:$dentistRow"), center.delivered.filter { it.startsWith("todo:") })
    assertEquals(setOf("todo:$choresRow", "todo:$choresRow:1"), center.removedDelivered.toSet())

    // Deleted on another device and merged in: the sync's clear takes the dentist's card at once.
    TodoStore(db) { now }.delete(dentist)
    refill.clearClosed()
    assertTrue(center.delivered.none { it.startsWith("todo:") })
  }

  @Test
  fun done_on_the_card_takes_the_cards_returns_away_too() = withRefill { db, center, refill, _ ->
    fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val choresRow = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 15, 20)
    center.tick()
    refill.answer(PhoneActions.TODO_DONE, "todo:$choresRow:1", mapOf(PhoneActions.ITEM to "$chores"))
    assertTrue(center.delivered.none { it.startsWith("todo:$choresRow") })
    assertTrue(center.pending.keys.none { it.startsWith("todo:$choresRow") })
  }

  @Test
  fun only_to_dos_own_ids_name_a_reminder() {
    assertEquals(12L, TodoNotifications.reminderOf("todo:12"))
    assertEquals(12L, TodoNotifications.reminderOf("todo:12:3"))
    assertEquals(null, TodoNotifications.reminderOf("todo:12:x"))
    assertEquals(null, TodoNotifications.reminderOf("bedtime:2026-12-08:Bed"))
    assertEquals(null, TodoNotifications.reminderOf("remind:12"))
  }

  /** The made-up week: the Tuesday shift from home, a reminder at 3 PM, and no Sunday summary. Returns the reminder's item. */
  private suspend fun fill(db: WaypointDatabase): Long {
    val store = EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC })
    store.setWorkFromHome(true)
    store.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    val dentist = db.items().insert(ItemEntity(kind = "Reminder", title = "Made-up dentist", dueDate = "2026-12-07", dueTime = "15:00"))
    db.reminders().insert(ReminderEntity(itemId = dentist, remindAt = "2026-12-07T15:00:00"))
    return dentist
  }

  private fun withRefill(block: suspend (WaypointDatabase, FakeCenter, NotificationRefill, EveningStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val prefs = MemoryKeyValues()
      val store = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
      store.setWeekOn(false)
      val center = FakeCenter { now }
      runBlocking { block(db, center, NotificationRefill(center, PhoneReminders(db, { now }), store, prefs), store) }
    } finally {
      db.close()
    }
  }

  /**
   * The iPhone's notification center, in memory: what's waiting, what went out and stays in the list, and what was
   * shown at once. As on the phone, each one goes out when its time comes ([tick], before every look).
   */
  class FakeCenter(private val clock: () -> LocalDateTime) : PhoneNotificationCenter {
    var access = NotificationAccess.NotAsked
    val pending = LinkedHashMap<String, PhoneNotification>()
    val delivered = ArrayList<String>()
    val shown = ArrayList<PhoneNotification>()
    var categories: List<PhoneCategory> = emptyList()
    /** The category ids set when each one shown at once went out. */
    val categoriesWhenShown = ArrayList<Set<String>>()

    override suspend fun access() = access

    override suspend fun pending(): List<String> {
      tick()
      return pending.values.sortedBy { it.at }.map { it.id }
    }

    override suspend fun delivered(): List<String> {
      tick()
      return delivered.toList()
    }

    override suspend fun setCategories(categories: List<PhoneCategory>) {
      this.categories = categories
    }

    override suspend fun add(notification: PhoneNotification, now: Boolean): String? {
      if (access != NotificationAccess.Allowed) return "Notifications are not allowed for this application"
      if (now) {
        categoriesWhenShown += categories.map { it.id }.toSet()
        shown += notification
        delivered += notification.id
      } else {
        pending.remove(notification.id)
        pending[notification.id] = notification
      }
      return null
    }

    override suspend fun remove(ids: List<String>) {
      ids.forEach { pending.remove(it) }
    }

    override suspend fun removeDelivered(ids: List<String>) {
      removedDelivered += ids
      delivered.removeAll(ids.toSet())
    }

    /** Every id [removeDelivered] was asked to take out, in order. */
    val removedDelivered = ArrayList<String>()

    /** What's come due goes out: off the waiting list, into the phone's list. */
    fun tick() {
      val due = pending.values.filter { it.at <= clock() }.map { it.id }
      due.forEach { pending.remove(it) }
      delivered += due
    }
  }
}
