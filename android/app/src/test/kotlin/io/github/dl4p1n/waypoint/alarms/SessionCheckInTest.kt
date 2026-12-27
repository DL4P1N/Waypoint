package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.core.session.Session
import io.github.dl4p1n.waypoint.core.session.SessionMachine
import io.github.dl4p1n.waypoint.core.session.SessionPrompt
import io.github.dl4p1n.waypoint.core.session.SessionStatus
import io.github.dl4p1n.waypoint.core.session.onCard
import java.time.LocalDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two-minute check-in while notifications are off, and once they're back. A made-up task, the clock held still. */
class SessionCheckInTest {
  private val started = LocalDateTime.of(2026, 12, 8, 16, 0)
  private var now = started
  private var allowed = true
  private var session =
    SessionMachine.trial(
        Session(itemId = 1, taskTitle = "Made-up essay", action = "Open the draft", status = SessionStatus.Active, startedAt = started, begunAt = started, method = Activation.TODO_METHOD),
        started,
      )
      .session
  private val shown = ArrayList<SessionPrompt>()

  /** As SessionRepository.takeDuePrompt: the session's check-in once it's due, taken as it's read. */
  private val checkIn =
    SessionCheckIn(
      canShow = { allowed },
      take = {
        val (cleared, prompt) = SessionMachine.takePrompt(session, now)
        session = cleared
        prompt
      },
      show = { shown += it },
    )

  @Test
  fun it_goes_out_once_when_the_two_minutes_are_up() = runTest {
    checkIn.run()
    assertTrue(shown.isEmpty())

    now = started.plusMinutes(2)
    checkIn.run()
    checkIn.run()
    assertEquals(listOf("Two minutes are up"), shown.map { it.headline })
    assertNull(session.promptAt)
    assertEquals(Activation.KEEP_GOING, session.action)
  }

  @Test
  fun two_sessions_check_ins_are_two_notifications() {
    // The essay's trial, then the laundry's a minute later, which put the essay aside. Both are unread at 4:04.
    val essay = SessionMachine.trial(session.copy(id = 7), started).session
    val laundry = SessionMachine.trial(session.copy(id = 8, itemId = 2, taskTitle = "Made-up laundry"), started.plusMinutes(1)).session
    val first = SessionMachine.takePrompt(essay, started.plusMinutes(4)).second!!
    val second = SessionMachine.takePrompt(laundry, started.plusMinutes(4)).second!!

    assertEquals(listOf(7L, 8L), listOf(first.sessionId, second.sessionId))
    assertEquals(listOf("session-7", "session-8"), listOf(SessionCheckIn.tagOf(first), SessionCheckIn.tagOf(second)))
  }

  @Test
  fun one_still_showing_is_taken_down_once_its_session_is_over() = runTest {
    val showing = mutableListOf(7L, 8L)
    var ended = emptyList<Long>()
    val checkIn = SessionCheckIn(canShow = { true }, take = { null }, show = {}, showing = { showing.toList() }, over = { ids -> ids.filter { it in ended } }, takeDown = { showing -= it })

    checkIn.clearOver()
    assertEquals(listOf(7L, 8L), showing)

    ended = listOf(7L)
    checkIn.clearOver()
    assertEquals(listOf(8L), showing)
    assertEquals(listOf<Long?>(8L, null, null), listOf(SessionCheckIn.sessionOf(SessionCheckIn.tagOf(8)), SessionCheckIn.sessionOf("leave-8"), SessionCheckIn.sessionOf(null)))
  }

  @Test
  fun one_that_cannot_show_is_kept_and_goes_out_once_notifications_are_back() = runTest {
    allowed = false
    now = started.plusMinutes(2)
    checkIn.run()
    assertTrue(shown.isEmpty())
    assertNotNull("The check-in was used up unseen", session.promptAt)

    // Turned back on, or the app opened with them on, ten minutes later.
    allowed = true
    now = started.plusMinutes(12)
    checkIn.run()
    checkIn.run()
    assertEquals(listOf("Two minutes are up"), shown.map { it.headline })
    assertNull(session.promptAt)
  }

  @Test
  fun one_held_for_an_hour_goes_quietly_as_one_missed_with_the_phone_off_does() = runTest {
    allowed = false
    now = started.plusMinutes(2)
    checkIn.run()
    assertNotNull(session.promptAt)

    allowed = true
    now = started.plusMinutes(62)
    checkIn.run()
    assertTrue(shown.isEmpty())
    assertNull(session.promptAt)
    assertEquals(Activation.KEEP_GOING, session.action)
  }

  @Test
  fun the_session_card_says_it_when_no_notification_can() = runTest {
    allowed = false
    now = started.plusMinutes(3)
    checkIn.run()

    assertEquals("Two minutes are up.", checkIn.forCard()?.onCard())
    assertEquals(Activation.KEEP_GOING, session.action)
    assertNull(checkIn.forCard())
    assertTrue(shown.isEmpty())
  }

  @Test
  fun the_session_card_leaves_it_to_the_notification_when_that_can_show() = runTest {
    now = started.plusMinutes(2)
    assertNull(checkIn.forCard())
    assertNotNull(session.promptAt)

    checkIn.run()
    assertEquals(1, shown.size)
  }

  @Test
  fun one_that_is_waiting_sets_no_alarm_that_would_go_off_at_once() {
    val due = started.plusMinutes(2)
    assertEquals(due, checkIn.nextAt(due, started))
    // It can show, so the phone wakes to say it.
    assertEquals(due, checkIn.nextAt(due, started.plusMinutes(5)))

    allowed = false
    assertEquals(due, checkIn.nextAt(due, started))
    assertNull(checkIn.nextAt(due, started.plusMinutes(5)))
    assertNull(checkIn.nextAt(null, started))
  }
}
