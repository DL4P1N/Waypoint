package io.github.dl4p1n.waypoint.sessions

import io.github.dl4p1n.waypoint.core.session.SavedSpot
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

class SessionMachineTest {
  private val now = LocalDateTime(2026, 12, 10, 9, 0)

  private fun started(steps: List<Step> = emptyList(), spot: SavedSpot? = null) = SessionMachine.start(1, "Paper 2", steps, spot, Activation.TODO_METHOD, now)

  @Test
  fun a_new_session_starts_on_the_first_open_step_or_a_ready_made_one() {
    val withSteps = started(listOf(Step(5, "Find three sources"), Step(6, "Outline")))
    assertEquals("Find three sources", withSteps.session.action)
    assertEquals(5L, withSteps.session.stepId)
    assertEquals("Your only job right now: Find three sources. You don't have to do the rest yet.", withSteps.reply)

    val bare = started()
    assertEquals(Activation.fallback(0), bare.session.action)
    assertNull(bare.session.stepId)
  }

  @Test
  fun a_saved_spot_gives_the_first_action_and_says_where_things_stopped() {
    val spot = SavedSpot(1, "Paper 2", "the intro", "Write the second paragraph", listOf("C:\\made-up\\paper.docx", "https://example.com/paper"), emptyList(), now)
    val outcome = started(spot = spot)
    assertEquals("Write the second paragraph", outcome.session.action)
    assertEquals("https://example.com/paper", outcome.session.resource)
    assertTrue(outcome.reply.startsWith("Last time you stopped at: the intro."))
  }

  @Test
  fun did_it_checks_the_step_off_then_moves_to_the_next_then_offers_two_minutes() {
    val steps = listOf(Step(5, "Find three sources"), Step(6, "Outline"))
    val first = SessionMachine.didIt(started(steps).session, steps, now)
    assertEquals(5L, first.stepDone)
    assertEquals("Outline", first.session.action)
    assertEquals("Next: Outline.", first.reply)
    assertEquals(now, first.session.begunAt)

    val second = SessionMachine.didIt(first.session, steps.drop(1), now)
    assertEquals(6L, second.stepDone)
    assertEquals(Activation.TRIAL_OFFER, second.session.action)

    val done = SessionMachine.didIt(second.session, emptyList(), now)
    assertEquals(SessionStatus.Finished, done.session.status)
    assertEquals(now, done.session.endedAt)
  }

  @Test
  fun smaller_puts_a_smaller_action_first_and_the_old_one_comes_back() {
    val start = started(listOf(Step(5, "Find three sources")))
    val smaller = SessionMachine.smaller(start.session, now)
    assertEquals(Activation.fallback(0), smaller.session.action)
    assertEquals(listOf("Find three sources"), smaller.session.queue)

    val back = SessionMachine.didIt(smaller.session, listOf(Step(5, "Find three sources")), now)
    assertEquals("Find three sources", back.session.action)
    assertNull(back.stepDone)
    assertEquals(emptyList(), back.session.queue)
  }

  @Test
  fun a_trial_checks_in_once_when_two_minutes_are_up_and_not_at_all_when_long_past() {
    val begun = SessionMachine.didIt(started().session, emptyList(), now).session
    val trial = SessionMachine.trial(begun, now).session
    assertEquals(LocalDateTime(2026, 12, 10, 9, 2), trial.promptAt)
    assertEquals(Activation.KEEP_GOING, trial.action)
    assertFalse(trial.canTrial)

    assertNull(SessionMachine.takePrompt(trial, LocalDateTime(2026, 12, 10, 9, 1)).second)
    val (cleared, prompt) = SessionMachine.takePrompt(trial, LocalDateTime(2026, 12, 10, 9, 2))
    assertEquals("Two minutes are up.", prompt?.onCard())
    assertNull(cleared.promptAt)
    assertNull(SessionMachine.takePrompt(cleared, LocalDateTime(2026, 12, 10, 9, 3)).second)

    val (late, nothing) = SessionMachine.takePrompt(trial, LocalDateTime(2026, 12, 10, 10, 0))
    assertNull(nothing)
    assertNull(late.promptAt)
  }

  @Test
  fun a_session_whose_task_is_done_is_over_and_one_left_overnight_is_paused() {
    val session = started().session
    assertEquals(SessionStatus.Finished, SessionMachine.catchUp(session, taskOpen = false, stepOpen = false, emptyList(), now).status)
    val nextDay = SessionMachine.catchUp(session, taskOpen = true, stepOpen = false, emptyList(), LocalDateTime(2026, 12, 11, 9, 0))
    assertEquals(SessionStatus.Paused, nextDay.status)
    assertTrue(nextDay.wentStale)
  }

  @Test
  fun open_the_work_takes_web_pages_only() {
    assertEquals("https://example.com/a", SafeResource.check(" https://example.com/a "))
    assertNull(SafeResource.check("C:\\made-up\\run.exe"))
    assertNull(SafeResource.check("file:///made-up"))
    assertNull(SafeResource.check("https://example.com/a b"))
  }
}

class SessionStoreTest {
  private var now = LocalDateTime(2026, 12, 10, 9, 0)

  private class Parts(val db: WaypointDatabase, val todo: TodoStore, val store: SessionStore)

  private fun withStore(block: suspend Parts.() -> Unit) = SyncDbTesting.withDatabase { db ->
    val todo = TodoStore(db) { now }
    Parts(db, todo, SessionStore(db, { now }, finish = { todo.finish(it) })).block()
  }

  private suspend fun Parts.task(title: String, parent: Long? = null) = db.items().insert(ItemEntity(kind = "Task", title = title, parentItemId = parent))

  @Test
  fun start_now_makes_a_session_on_the_tasks_first_step_and_did_it_checks_it_off() = withStore {
    val paper = task("Paper 2")
    val sources = task("Find three sources", paper)
    task("Outline", paper)

    val reply = store.start(paper)
    assertEquals("Find three sources", reply.session?.action)
    assertEquals("Paper 2", store.current()?.taskTitle)
    assertTrue(db.sessions().newest("Active")!!.uid.isNotEmpty(), "a session gets a uid, so it syncs")

    val next = store.didIt()
    assertEquals("Next: Outline.", next.text)
    assertTrue(db.items().find(sources)!!.done)
    assertEquals("Outline", store.current()?.action)
  }

  // The energy buttons start a step itself, not its task.
  @Test
  fun did_it_checks_off_a_step_that_was_started_by_itself() = withStore {
    val paper = task("Paper 2")
    val intro = task("Write the introduction", paper)
    store.start(intro)
    store.didIt()
    assertTrue(db.items().find(intro)!!.done)
    assertNull(store.current())
    assertFalse(db.items().find(paper)!!.done)
  }

  @Test
  fun a_tiny_step_starts_one_smaller() = withStore {
    val reply = store.start(task("Paper 2"), tinyStep = true)
    assertEquals(Activation.fallback(0), reply.session?.action)
    assertEquals(1, reply.session?.smallerCount)
  }

  @Test
  fun starting_another_task_pauses_the_first_and_starting_the_first_again_picks_it_up() = withStore {
    val paper = task("Paper 2")
    val lab = task("Lab report")
    val first = store.start(paper).session!!
    store.smaller()
    store.start(lab)
    assertEquals("Lab report", store.active()?.taskTitle)
    assertEquals(SessionStatus.Paused, db.sessions().find(first.id)!!.toSession().status)

    val again = store.start(paper).session!!
    assertEquals(first.id, again.id)
    assertEquals(1, again.smallerCount)
    assertEquals("Paper 2", store.active()?.taskTitle)
  }

  @Test
  fun pause_keeps_the_place_and_pick_up_brings_it_back() = withStore {
    store.start(task("Paper 2"))
    val paused = store.pause()
    assertEquals("Okay, your place in Paper 2 is saved.", paused.text)
    assertNull(store.active())
    assertEquals(SessionStatus.Paused, store.current()?.status)
    assertEquals(SessionStatus.Active, store.resume().session?.status)
    assertNotNull(store.active())
  }

  @Test
  fun end_stops_with_nothing_marked_done() = withStore {
    val paper = task("Paper 2")
    val session = store.start(paper).session!!
    val ended = store.end(session.id)
    assertEquals("Okay, stopped. Paper 2 is still on your list.", ended.text)
    assertNull(ended.session)
    assertNull(store.current())
    assertFalse(db.items().find(paper)!!.done)
    assertEquals(Activation.SESSION_ALREADY_ENDED, store.end(session.id).text)
  }

  @Test
  fun finishing_the_task_on_to_do_ends_its_session() = withStore {
    val paper = task("Paper 2")
    store.start(paper)
    todo.finish(paper)
    assertNull(store.current())
    assertEquals(Activation.NOTHING_IN_PROGRESS, store.didIt().text)
  }

  @Test
  fun the_two_minute_check_in_comes_once() = withStore {
    store.start(task("Paper 2"))
    store.didIt()
    store.trial()
    assertEquals(LocalDateTime(2026, 12, 10, 9, 2), store.nextPromptAt())
    assertNull(store.takeDuePrompt())
    now = LocalDateTime(2026, 12, 10, 9, 2)
    assertEquals("Two minutes are up.", store.takeDuePrompt()?.onCard())
    assertNull(store.takeDuePrompt())
    assertNull(store.nextPromptAt())
  }

  @Test
  fun a_check_in_left_by_the_task_that_was_put_aside_still_comes_once() = withStore {
    store.start(task("Paper 2"))
    store.didIt()
    store.trial()
    now = LocalDateTime(2026, 12, 10, 9, 1)
    store.start(task("Lab report"))

    now = LocalDateTime(2026, 12, 10, 9, 2)
    assertEquals("Two minutes are up.", store.takeDuePrompt()?.onCard())
    assertNull(store.nextPromptAt(), "nothing is left to wake for")
    assertEquals("Lab report", store.active()?.taskTitle)
  }

  @Test
  fun a_put_aside_task_thats_since_finished_gives_no_check_in_and_the_next_one_still_comes() = withStore {
    val paper = task("Paper 2")
    store.start(paper)
    store.didIt()
    store.trial()
    now = LocalDateTime(2026, 12, 10, 9, 1)
    store.start(task("Lab report"))
    store.didIt()
    store.trial()
    // Paper 2 is checked off in To do before its two minutes are up.
    db.items().update(db.items().find(paper)!!.copy(done = true))

    now = LocalDateTime(2026, 12, 10, 9, 2)
    assertNull(store.takeDuePrompt())
    assertEquals(LocalDateTime(2026, 12, 10, 9, 3), store.nextPromptAt(), "Lab report's is still to come")
    now = LocalDateTime(2026, 12, 10, 9, 3)
    assertEquals("Two minutes are up.", store.takeDuePrompt()?.onCard())
    assertNull(store.nextPromptAt())
  }

  @Test
  fun a_task_that_is_gone_or_done_cannot_be_started() = withStore {
    val paper = task("Paper 2")
    todo.finish(paper)
    val reply = store.start(paper)
    assertEquals(Activation.NOTHING_TO_PICK, reply.text)
    assertNull(reply.session)
  }
}
