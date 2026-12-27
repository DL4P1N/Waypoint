package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.sessions.Activation
import io.github.dl4p1n.waypoint.sessions.Session
import io.github.dl4p1n.waypoint.sessions.SessionStatus
import io.github.dl4p1n.waypoint.sessions.SessionStore
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * The check-in when a Start session's two minutes are up, as the notification the iPhone sets ahead: over the shared
 * database with the session's own store, and the stand-in notification center of [NotificationRefillTest]. All made up.
 */
class SessionCheckInTest {
  private var now = LocalDateTime(2026, 12, 7, 14, 30)
  // The first session each database makes.
  private val id = SessionNotifications.id(1)

  private class Parts(val db: WaypointDatabase, val center: NotificationRefillTest.FakeCenter, val refill: NotificationRefill, val sessions: SessionStore, val evening: EveningStore, val todo: TodoStore)

  @Test
  fun try_2_minutes_sets_one_check_in_for_when_they_are_up_and_a_tap_opens_to_do() = withRefill {
    trial("Made-up essay")
    val report = refill.refill()

    assertEquals(1, report.session)
    assertTrue("session=1" in report.describe())
    val set = center.pending.getValue(id)
    assertEquals(LocalDateTime(2026, 12, 7, 14, 32), set.at)
    assertEquals("Two minutes are up", set.title)
    assertEquals("Nice. Keep going, or stop here. Both are fine.", set.body)
    assertEquals(PhoneKind.Session, set.kind)
    assertNull(set.category, "no buttons: the card has them")
    assertEquals(mapOf(PhoneActions.PAGE to "Todo"), set.extras)
    assertNull(set.exact, "two minutes on the phone's own clock")

    // Set again, it's the same one.
    refill.refill()
    assertEquals(1, center.pending.keys.count(SessionNotifications::isCheckIn))
  }

  @Test
  fun a_session_with_no_two_minutes_running_has_no_check_in() = withRefill {
    val essay = task("Made-up essay")
    sessions.start(essay)
    assertEquals(0, refill.refill().session)
    sessions.didIt()
    assertEquals(0, refill.refill().session)
    assertFalse(id in center.pending)
  }

  @Test
  fun pausing_takes_the_check_in_away() = withRefill {
    trial("Made-up essay")
    refill.refill()
    assertTrue(id in center.pending)

    sessions.pause()
    assertEquals(0, refill.refill().session)
    assertFalse(id in center.pending)
    // Nothing comes when the two minutes would have been up.
    now = now.plusMinutes(3)
    refill.refill()
    assertFalse(id in center.delivered)
    assertTrue(center.shown.none { it.id == id })
  }

  @Test
  fun a_task_put_aside_by_starting_another_keeps_its_check_in() = withRefill {
    trial("Made-up essay")
    refill.refill()
    now = now.plusMinutes(1)
    sessions.start(task("Made-up laundry"))

    assertEquals(1, refill.refill().session)
    val set = center.pending.values.single { it.kind == PhoneKind.Session }
    assertEquals(LocalDateTime(2026, 12, 7, 14, 32), set.at)
    assertEquals("Two minutes are up", set.title)
  }

  @Test
  fun the_new_task_gets_its_own_check_in_beside_it() = withRefill {
    trial("Made-up essay")
    now = now.plusMinutes(1)
    val laundry = trial("Made-up laundry")

    assertEquals(2, refill.refill().session)
    assertEquals(LocalDateTime(2026, 12, 7, 14, 32), center.pending.getValue(id).at)
    assertEquals(LocalDateTime(2026, 12, 7, 14, 33), center.pending.getValue(SessionNotifications.id(laundry.id)).at)
  }

  @Test
  fun one_put_aside_leaves_the_phones_list_once_the_card_has_said_it() = withRefill {
    trial("Made-up essay")
    sessions.start(task("Made-up laundry"))
    refill.refill()

    now = now.plusMinutes(3)
    refill.refill()
    assertTrue(id in center.delivered, "it went out, and nothing has answered it yet")

    assertEquals("Two minutes are up", sessions.takeDuePrompt()?.headline)
    refill.refill()
    assertFalse(id in center.delivered)
  }

  @Test
  fun picking_the_put_aside_task_up_again_takes_its_check_in_away() = withRefill {
    val essay = trial("Made-up essay")
    sessions.start(task("Made-up laundry"))
    refill.refill()
    assertTrue(id in center.pending)

    sessions.start(essay.itemId!!)
    assertEquals(0, refill.refill().session)
    assertFalse(id in center.pending)
  }

  @Test
  fun checking_off_the_put_aside_task_takes_its_check_in_away() = withRefill {
    val essay = trial("Made-up essay")
    sessions.start(task("Made-up laundry"))
    refill.refill()
    assertTrue(id in center.pending)

    todo.finish(essay.itemId!!)
    assertEquals(0, refill.refill().session)
    assertFalse(id in center.pending)
  }

  @Test
  fun ending_takes_the_check_in_away() = withRefill {
    val session = trial("Made-up essay")
    refill.refill()
    assertTrue(id in center.pending)

    sessions.end(session.id)
    refill.refill()
    assertFalse(id in center.pending)
  }

  @Test
  fun finishing_takes_the_check_in_away() = withRefill {
    trial("Made-up essay")
    refill.refill()
    assertTrue(id in center.pending)

    // Did it while the two minutes run: that was a real start, and the session is finished.
    sessions.didIt()
    assertNull(sessions.current())
    refill.refill()
    assertFalse(id in center.pending)
  }

  @Test
  fun a_session_is_over_once_ended_or_its_task_is_checked_off_and_not_while_put_aside() = withRefill {
    val essay = trial("Made-up essay")
    val laundry = trial("Made-up laundry")
    // The essay is put aside, the laundry going: neither is over.
    assertEquals(emptyList(), sessions.over(listOf(essay.id, laundry.id)))

    // Checked off from To do or by a sync, before the session is read again.
    todo.finish(essay.itemId!!)
    assertEquals(listOf(essay.id), sessions.over(listOf(essay.id, laundry.id)))

    sessions.end(laundry.id)
    assertEquals(listOf(laundry.id, 99L), sessions.over(listOf(laundry.id, 99L)))
  }

  @Test
  fun nothing_is_set_while_notifications_are_off() = withRefill {
    center.access = NotificationAccess.Denied
    trial("Made-up essay")
    val report = refill.refill()
    assertEquals(1, report.session)
    assertEquals(0, report.set)
    assertTrue(center.pending.isEmpty())
  }

  @Test
  fun it_is_not_held_for_the_night_as_the_pc_and_android_send_it() = withRefill {
    // The Tuesday shift from home at 8:00 puts bed at 11:15 PM on Monday.
    evening.setWorkFromHome(true)
    evening.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    now = LocalDateTime(2026, 12, 7, 23, 40)
    trial("Made-up essay")
    refill.refill()
    assertEquals(LocalDateTime(2026, 12, 7, 23, 42), center.pending.getValue(id).at)
  }

  @Test
  fun one_that_went_out_stays_in_the_phones_list_while_the_session_goes_on_and_leaves_when_it_is_over() = withRefill {
    val session = trial("Made-up essay")
    refill.refill()

    // The phone shows it by itself; the app wasn't running.
    now = now.plusMinutes(3)
    refill.refill()
    assertTrue(id in center.delivered)
    assertFalse(id in center.pending)
    assertTrue(center.shown.none { it.id == id }, "it went out once, by itself")

    // The app is opened and the card says it too: the notification is still the same news.
    assertEquals("Two minutes are up", sessions.takeDuePrompt()?.headline)
    refill.refill()
    assertTrue(id in center.delivered)

    sessions.end(session.id)
    refill.refill()
    assertFalse(id in center.delivered)
  }

  @Test
  fun on_a_full_list_it_is_the_reminder_furthest_off_that_waits_and_never_a_sooner_one() {
    val checkIn = SessionNotifications.plan(listOf(going(promptAt = now.plusMinutes(2))), now)
    fun reminders(count: Int) = (1..count).map { PhoneNotification("todo:$it", now.plusMinutes(60L * it), "Made-up reminder $it", "", PhoneKind.Todo) }

    // 70 reminders: 63 and the note without a session, 62 and the note with one.
    val without = NotificationSchedule.merge(reminders(70), emptyList())
    assertEquals(reminders(70).take(63).map { it.id } + NotificationSchedule.MORE_ID, without.map { it.id })
    val with = NotificationSchedule.merge(reminders(70), emptyList(), session = checkIn)
    assertEquals(NotificationSchedule.MAX_PENDING, with.size)
    assertEquals(listOf(id) + reminders(70).take(62).map { it.id } + NotificationSchedule.MORE_ID, with.map { it.id })
    // The note to open Waypoint still comes just after the last reminder kept.
    assertEquals(now.plusMinutes(60L * 62 + 1), with.last().at)

    // With room for everything, nothing waits and there's no note.
    val fits = NotificationSchedule.merge(reminders(63), emptyList(), session = checkIn)
    assertEquals(listOf(id) + reminders(63).map { it.id }, fits.map { it.id })

    // The budget's still only take what's free, after the check-in has its place.
    val money = (1..3).map { PhoneNotification("money:$it", now.plusMinutes(10L * it), "Made-up purchase $it", "", PhoneKind.Money) }
    val tight = NotificationSchedule.merge(reminders(62), emptyList(), money = money, session = checkIn)
    assertEquals(NotificationSchedule.MAX_PENDING, tight.size)
    assertEquals(listOf("money:1"), tight.filter { it.kind == PhoneKind.Money }.map { it.id })
    assertEquals(62, tight.count { it.kind == PhoneKind.Todo })
  }

  @Test
  fun a_real_reminder_keeps_its_place_and_its_time_beside_the_check_in() = withRefill {
    val call = db.items().insert(ItemEntity(kind = "Reminder", title = "Made-up call", dueDate = "2026-12-07", dueTime = "14:31"))
    val row = db.reminders().insert(ReminderEntity(itemId = call, remindAt = "2026-12-07T14:31:00"))
    refill.refill()
    val before = center.pending.getValue("todo:$row")

    val session = trial("Made-up essay")
    refill.refill()
    assertEquals(before, center.pending.getValue("todo:$row"))
    assertTrue(id in center.pending)

    sessions.end(session.id)
    refill.refill()
    assertEquals(before, center.pending.getValue("todo:$row"))
  }

  @Test
  fun only_a_session_with_its_time_still_ahead_has_one() {
    val at = now.plusMinutes(2)
    fun plan(session: Session) = SessionNotifications.plan(listOf(session), now).map { it.id }
    assertEquals(listOf(id), plan(going(promptAt = at)))
    // Paused with a time left on it is one put aside by starting something else: Pause clears the time.
    assertEquals(listOf(id), plan(going(promptAt = at).copy(status = SessionStatus.Paused)))
    assertEquals(emptyList(), SessionNotifications.plan(emptyList(), now))
    assertEquals(emptyList(), plan(going(promptAt = null)))
    assertEquals(emptyList(), plan(going(promptAt = null).copy(status = SessionStatus.Paused)))
    assertEquals(emptyList(), plan(going(promptAt = at).copy(status = SessionStatus.Finished)))
    assertEquals(emptyList(), plan(going(promptAt = now)), "its time has come: the phone has it already")

    // In the phone's list it stays while its session goes on, and goes once that's over or a new one is on its way.
    val delivered = listOf("todo:4", id)
    fun clear(vararg sessions: Session) = SessionNotifications.toClear(delivered, sessions.toList(), now)
    assertEquals(emptyList(), clear(going(promptAt = null)))
    assertEquals(emptyList(), clear(going(promptAt = now)))
    assertEquals(emptyList(), clear(going(promptAt = now).copy(status = SessionStatus.Paused)), "put aside, and not said yet")
    assertEquals(listOf(id), clear())
    assertEquals(listOf(id), clear(going(promptAt = null).copy(status = SessionStatus.Paused)))
    assertEquals(listOf(id), clear(going(promptAt = at)))
    assertEquals(emptyList(), SessionNotifications.toClear(listOf("todo:4"), emptyList(), now))
  }

  private fun going(promptAt: LocalDateTime?) =
    Session(
      id = 1,
      itemId = 1,
      taskTitle = "Made-up essay",
      action = Activation.KEEP_GOING,
      status = SessionStatus.Active,
      startedAt = now,
      begunAt = now,
      method = Activation.TODO_METHOD,
      promptAt = promptAt,
      promptKind = promptAt?.let { Activation.TRIAL_PROMPT },
    )

  private suspend fun Parts.task(title: String) = db.items().insert(ItemEntity(kind = "Task", title = title))

  /** A session on a new task with its first action done and Try 2 minutes pressed. */
  private suspend fun Parts.trial(title: String): Session {
    sessions.start(task(title))
    sessions.didIt()
    return sessions.trial().session!!
  }

  private fun withRefill(block: suspend Parts.() -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val prefs = MemoryKeyValues()
      val evening = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
      evening.setWeekOn(false)
      val center = NotificationRefillTest.FakeCenter { now }
      center.access = NotificationAccess.Allowed
      val todo = TodoStore(db) { now }
      val sessions = SessionStore(db, { now }, finish = { todo.finish(it) })
      val refill = NotificationRefill(center, PhoneReminders(db, { now }), evening, prefs, sessions = sessions::forCheckIns)
      runBlocking { Parts(db, center, refill, sessions, evening, todo).block() }
    } finally {
      db.close()
    }
  }
}
