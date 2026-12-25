package io.github.dl4p1n.waypoint.core.session

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session card's steps, from the PC's ActivationTests. */
class SessionMachineTest {
  private val now = LocalDate.of(2026, 11, 10).atTime(14, 0)

  private fun started(steps: List<Step> = emptyList(), spot: SavedSpot? = null) =
    SessionMachine.start(7, "Write the made up essay", steps, spot, Activation.TODO_METHOD, now)

  @Test
  fun starting_with_no_steps_opens_on_the_ready_made_first_action() {
    val outcome = started()

    assertEquals("Open it and look at it for ten seconds", outcome.session.action)
    assertEquals(
      "Your only job right now: Open it and look at it for ten seconds. You don't have to do the rest yet.",
      outcome.reply,
    )
    assertEquals(SessionStatus.Active, outcome.session.status)
    assertFalse(outcome.session.canTrial)
  }

  @Test
  fun starting_a_task_with_steps_opens_on_its_first_open_step() {
    val outcome = started(listOf(Step(11, "Find three sources"), Step(12, "Write the outline")))

    assertEquals("Find three sources", outcome.session.action)
    assertEquals(11L, outcome.session.stepId)
  }

  @Test
  fun a_saved_spot_opens_on_its_next_step_and_link_and_says_where_it_stopped() {
    val spot = SavedSpot(1, "Made up essay", "second paragraph", "Write the topic sentence", listOf("https://docs.example.com/essay"), emptyList(), now.toKotlinLocalDateTime())

    val outcome = started(spot = spot)

    assertEquals(
      "Last time you stopped at: second paragraph. Your only job right now: Write the topic sentence. You don't have to do the rest yet.",
      outcome.reply,
    )
    assertEquals("https://docs.example.com/essay", outcome.session.resource)
  }

  @Test
  fun make_it_smaller_uses_the_ready_steps_one_smaller_each_time_then_stays() {
    var session = started(listOf(Step(11, "Find three sources"))).session

    val first = SessionMachine.smaller(session, now)
    assertEquals("Smaller, then: Open it and look at it for ten seconds.", first.reply)
    assertEquals(listOf("Find three sources"), first.session.queue)
    session = first.session

    session = SessionMachine.smaller(session, now).session
    assertEquals("Get it on your screen or in your hands, and do nothing else yet", session.action)
    session = SessionMachine.smaller(session, now).session
    assertEquals("Say out loud what the very first bit is", session.action)
    val last = SessionMachine.smaller(session, now)
    assertEquals("Say out loud what the very first bit is", last.session.action)
    assertEquals(4, last.session.smallerCount)
    // The same action isn't queued twice.
    assertEquals(session.queue, last.session.queue)
  }

  @Test
  fun a_tiny_step_on_a_fresh_start_keeps_the_ready_step_and_counts_it() {
    val smaller = SessionMachine.smaller(started().session, now)

    assertEquals("Smaller, then: Open it and look at it for ten seconds.", smaller.reply)
    assertEquals(emptyList<String>(), smaller.session.queue)
    assertEquals(1, smaller.session.smallerCount)
  }

  @Test
  fun did_it_brings_up_what_was_queued_then_checks_off_the_step_and_moves_on() {
    val steps = listOf(Step(11, "Find three sources"), Step(12, "Write the outline"))
    val smaller = SessionMachine.smaller(started(steps).session, now).session

    val back = SessionMachine.didIt(smaller, steps, now.plusMinutes(1))
    assertEquals("Next: Find three sources.", back.reply)
    assertEquals(now.plusMinutes(1), back.session.begunAt)
    assertNull(back.stepDone)

    val next = SessionMachine.didIt(back.session, steps, now.plusMinutes(5))
    assertEquals(11L, next.stepDone)
    assertEquals("Next: Write the outline.", next.reply)
    assertEquals(12L, next.session.stepId)
    // Begun keeps the first time something was done.
    assertEquals(now.plusMinutes(1), next.session.begunAt)
  }

  @Test
  fun did_it_with_nothing_left_offers_two_minutes_then_ends_on_the_next() {
    val first = SessionMachine.didIt(started().session, emptyList(), now)

    assertEquals("Nice, you've started. Want to try it for two minutes?", first.reply)
    assertEquals(Activation.TRIAL_OFFER, first.session.action)
    assertTrue(first.session.canTrial)

    val done = SessionMachine.didIt(first.session, emptyList(), now)
    assertEquals("Nice. That's a real start, and you can stop here or carry on.", done.reply)
    assertEquals(SessionStatus.Finished, done.session.status)
  }

  @Test
  fun try_two_minutes_checks_in_once_when_they_are_up() {
    val offered = SessionMachine.didIt(started().session, emptyList(), now).session

    val trial = SessionMachine.trial(offered, now)
    assertEquals("Two minutes, starting now. I'll check in once, and you can stop then.", trial.reply)
    assertEquals(Activation.KEEP_GOING, trial.session.action)
    assertEquals(now.plusMinutes(2), trial.session.promptAt)
    assertFalse(trial.session.canTrial)

    assertNull(SessionMachine.takePrompt(trial.session, now.plusMinutes(1)).second)
    val (after, prompt) = SessionMachine.takePrompt(trial.session, now.plusMinutes(2))
    assertEquals(SessionPrompt("Two minutes are up", "Nice. Keep going, or stop here. Both are fine."), prompt)
    assertNull(after.promptAt)

    // A trial long past has nothing left to say.
    assertNull(SessionMachine.takePrompt(trial.session, now.plusHours(1)).second)
  }

  @Test
  fun pause_keeps_the_place_and_pick_up_brings_it_back() {
    val session = started().session

    val paused = SessionMachine.pause(session)
    assertEquals("Okay, your place in Write the made up essay is saved.", paused.reply)
    assertEquals(SessionStatus.Paused, paused.session.status)

    val back = SessionMachine.resume(paused.session, now.plusHours(1))
    assertEquals(SessionStatus.Active, back.session.status)
    assertEquals(Activation.jobReply(session.action), back.reply)
    assertEquals(now.plusHours(1), back.session.touchedAt)
  }

  @Test
  fun end_stops_with_nothing_marked_done() {
    val ended = SessionMachine.cancel(started().session, now)

    assertEquals("Okay, stopped. Write the made up essay is still on your list.", ended.reply)
    assertEquals(SessionStatus.Canceled, ended.session.status)
    assertEquals(now, ended.session.endedAt)
    assertNull(ended.stepDone)
  }

  @Test
  fun a_session_left_alone_too_long_counts_as_paused() {
    val session = started().session

    val later = SessionMachine.catchUp(session, true, false, emptyList(), now.plusHours(13))
    assertEquals(SessionStatus.Paused, later.status)
    assertTrue(later.wentStale)

    // Past 4 AM the next day and a few hours on, it's over for the day too.
    assertTrue(Activation.isStale(LocalDateTime.of(2026, 11, 10, 23, 0), LocalDateTime.of(2026, 11, 11, 4, 30)))
    assertFalse(Activation.isStale(LocalDateTime.of(2026, 11, 11, 1, 0), LocalDateTime.of(2026, 11, 11, 3, 30)))
    assertEquals(session, SessionMachine.catchUp(session, true, false, emptyList(), now.plusHours(2)))
  }

  @Test
  fun a_session_whose_task_was_finished_elsewhere_is_over() {
    val over = SessionMachine.catchUp(started().session, false, false, emptyList(), now.plusMinutes(5))

    assertEquals(SessionStatus.Finished, over.status)
  }

  @Test
  fun a_step_checked_off_elsewhere_moves_the_session_on() {
    val steps = listOf(Step(11, "Find three sources"), Step(12, "Write the outline"))
    val session = started(steps).session

    val moved = SessionMachine.catchUp(session, true, false, listOf(Step(12, "Write the outline")), now.plusMinutes(5))

    assertEquals("Write the outline", moved.action)
    assertEquals(12L, moved.stepId)
  }

  @Test
  fun only_web_links_can_be_opened() {
    assertEquals("https://docs.example.com/essay", SafeResource.check(" https://docs.example.com/essay "))
    assertNull(SafeResource.check("C:\\made up\\essay.docx"))
    assertNull(SafeResource.check("javascript:alert(1)"))
    assertNull(SafeResource.check("file:///sdcard/essay.pdf"))
    assertNull(SafeResource.check(null))
  }
}
