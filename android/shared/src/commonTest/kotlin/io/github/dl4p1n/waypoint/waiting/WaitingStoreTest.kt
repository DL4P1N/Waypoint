package io.github.dl4p1n.waypoint.waiting

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * Waiting on's shared writes on the database as the iPhone opens it, on the iPhone simulator and the JVM: the
 * waiting_on row and its one nudge, as the Android app's WaitingRepository leaves them. All the data is made up.
 */
class WaitingStoreTest {
  // A Wednesday.
  private var now = LocalDateTime(2026, 12, 9, 9, 30, 0)

  @Test
  fun marking_a_task_saves_the_wait_and_one_nudge() = withStore { db, store, rearmed ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Refund for the made up headphones"))
    assertEquals(WaitingOn.SAY_WHO, store.mark(id, "  ", null, null))
    assertNull(store.mark(id, " Made Up Shop ", null, " help@example.com "))

    val wait = assertNotNull(store.find(id))
    assertEquals("Made Up Shop", wait.who)
    // The title says nothing about what it's about, so the title is the topic.
    assertEquals("Refund for the made up headphones", wait.topic)
    assertEquals(LocalDate(2026, 12, 14), wait.followUpOn)
    assertEquals(LocalDateTime(2026, 12, 9, 9, 30), wait.since)
    assertEquals("help@example.com", wait.email)
    assertEquals(mapOf(id to wait), store.observe().first())
    assertEquals(listOf(wait), store.observeList().first())
    assertEquals(setOf(id), store.waitingAmong(listOf(id, 99)))
    assertEquals(1, rearmed())

    val nudges = db.reminders().forItem(id)
    assertEquals(listOf("2026-12-14T10:00:00"), nudges.map { it.remindAt })
    assertEquals(WaitingOn.nudgeMessage(wait), nudges.single().message)

    // Marking it again moves the wait and keeps the one nudge, and an email left empty keeps the old one.
    assertNull(store.mark(id, "Made Up Shop", LocalDate(2026, 12, 20), null))
    assertEquals(LocalDate(2026, 12, 20), store.find(id)!!.followUpOn)
    assertEquals("help@example.com", store.find(id)!!.email)
    assertEquals(listOf("2026-12-20T10:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun only_open_items_can_wait() = withStore { db, store, _ ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up form", done = true))
    assertEquals(WaitingOn.ONLY_OPEN, store.mark(id, "Prof. Ash", null, null))
    assertEquals(WaitingOn.ONLY_OPEN, store.mark(404, "Prof. Ash", null, null))
    assertTrue(store.open().isEmpty())
  }

  @Test
  fun still_waiting_moves_the_nudge_and_lets_a_reply_go() = withStore { db, store, _ ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Hear back from Prof. Ash about the made up extension"))
    assertNull(store.mark(id, "Prof. Ash", null, null))
    val wait = store.find(id)!!
    assertEquals("the made up extension", wait.topic)
    // The PC saw their reply.
    db.waiting().update(db.waiting().find(id)!!.copy(repliedAt = "2026-12-10T08:00:00", replySubject = "Re: extension"))
    db.reminders().insert(ReminderEntity(itemId = id, remindAt = "2026-12-10T08:00:00", message = WaitingOn.replyMessage("Prof. Ash", "Re: extension")))
    db.reminders().insert(ReminderEntity(itemId = id, remindAt = "2026-12-12T08:00:00", message = "Made up own reminder"))

    now = LocalDateTime(2026, 12, 10, 12, 0, 0)
    assertEquals("Still waiting on Prof. Ash. I'll check in Monday.", store.applyWord("still waiting"))
    val moved = store.find(id)!!
    assertNull(moved.repliedAt)
    assertEquals(LocalDate(2026, 12, 14), moved.followUpOn)
    assertEquals(
      listOf("2026-12-12T08:00:00" to "Made up own reminder", "2026-12-14T10:00:00" to WaitingOn.nudgeMessage(moved)),
      db.reminders().forItem(id).map { it.remindAt to it.message }.sortedBy { it.first },
    )
  }

  @Test
  fun a_short_reply_answers_only_a_wait_that_is_due() = withStore { db, store, _ ->
    assertNull(store.applyWord("still waiting"))
    assertEquals(WaitingOn.NOBODY, store.stillWaiting(null, null))
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up refund"))
    store.mark(id, "Made Up Shop", null, null)
    // Not due until Monday.
    assertNull(store.applyWord("draft follow up"))
    assertNull(store.applyWord("hello there"))
    now = LocalDateTime(2026, 12, 14, 10, 5, 0)
    assertEquals(WaitingOn.draftReply(store.find(id)!!), store.applyWord("draft follow up"))
  }

  @Test
  fun following_up_after_they_wrote_back_drops_the_one_planned_for_later() = withStore { db, store, rearmed ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up refund"))
    store.mark(id, "Made Up Shop", LocalDate(2026, 12, 20), null)
    val planned = db.reminders().forItem(id).single()

    // Nobody wrote back yet, so the check on the 20th is still wanted.
    store.followedUp(id)
    assertEquals(listOf(planned), db.reminders().forItem(id))
    assertEquals(1, rearmed())

    // The PC saw someone write back, and keeps the 20th in case it wasn't them.
    db.waiting().update(db.waiting().find(id)!!.copy(repliedAt = "2026-12-10T08:00:00", replySubject = "Re: refund"))
    db.reminders().insert(ReminderEntity(itemId = id, remindAt = "2026-12-12T08:00:00", message = "Made up own reminder"))
    now = LocalDateTime(2026, 12, 10, 12, 0, 0)
    assertEquals(WaitingOn.draftReply(store.find(id)!!), store.applyWord("draft follow up"))
    assertEquals(listOf("Made up own reminder"), db.reminders().forItem(id).map { it.message })
    assertEquals(2, rearmed())
    assertNotNull(store.find(id))
  }

  @Test
  fun stopping_keeps_the_task_and_drops_the_nudge() = withStore { db, store, rearmed ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Deadline.name, title = "Made up grant form", dueDate = "2026-12-20"))
    store.mark(id, "Dr. Birch", null, null)
    val stopped = assertNotNull(store.stop(id))
    assertEquals("Dr. Birch", stopped.who)
    assertNull(store.find(id))
    assertNull(db.waiting().find(id))
    assertTrue(db.reminders().forItem(id).isEmpty())
    assertNotNull(db.items().find(id))
    assertNull(store.stop(id))
    assertEquals(3, rearmed())
  }

  @Test
  fun a_finished_item_stops_showing_as_waiting() = withStore { db, store, _ ->
    val id = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up reply"))
    store.mark(id, "Prof. Ash", null, null)
    db.items().update(db.items().find(id)!!.copy(done = true))
    assertTrue(store.observe().first().isEmpty())
    // The row stays for a reopen.
    assertNotNull(db.waiting().find(id))
  }

  private fun withStore(block: suspend (WaypointDatabase, WaitingStore, () -> Int) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    var rearms = 0
    try {
      runBlocking { block(db, WaitingStore(db, { now }) { rearms++ }) { rearms } }
    } finally {
      db.close()
    }
  }
}
