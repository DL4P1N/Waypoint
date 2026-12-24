package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.todo.AfterDue
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What Android does by itself when a reminder goes off never beats a change made elsewhere that it hasn't heard of. */
class SyncSettleTest {
  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val at = LocalDateTime(2026, 12, 8, 15, 0)

  private suspend fun fired(db: WaypointDatabase, recurrence: String?, rule: AfterDue): Pair<RoomSyncStore, Long> {
    val todo = TodoStore(db) { at }
    val id = todo.insert(ItemEntity(kind = ItemKind.Reminder.name, title = "Made up call", dueDate = "2026-12-08", dueTime = "15:00", recurrence = recurrence))
    db.reminders().insert(ReminderEntity(itemId = id, remindAt = "2026-12-08T15:00:00"))
    val store = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { TimeZone.UTC })
    store.turnOn(Instant.fromEpochMilliseconds(START))
    assertEquals(listOf(id), todo.settleDue { _, _ -> rule }.map { it.first.id })
    return store to id
  }

  /** The PC moved the item to tomorrow noon after sync last ran and before the reminder went off, and only syncs now. */
  private suspend fun pcMovesIt(store: RoomSyncStore, id: Long) {
    val (_, mine) = store.itemRecord(id)!!
    val reminder = JsonObject(mapOf("at" to JsonPrimitive("2026-12-09T12:00:00"), "message" to JsonPrimitive(null as String?), "follow_up" to JsonPrimitive(false)))
    val value = JsonObject(mine.groups.getValue("schedule").value + mapOf("due_date" to JsonPrimitive("2026-12-09"), "due_time" to JsonPrimitive("12:00"), "reminders" to JsonArray(listOf(reminder))))
    store.stage(pc, listOf(mine.copy(groups = mine.groups + ("schedule" to SyncGroup("${START + 60_000}-0000-3f2a9c1b", mine.born, value)))))
    assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 1), Clock.System.now()).refused)
  }

  @Test
  fun a_reminder_that_went_off_doesnt_undo_a_move_made_on_the_pc() = SyncDbTesting.withDatabase { db ->
    val (store, id) = fired(db, null, AfterDue.Drop)
    assertTrue(db.reminders().forItem(id).isEmpty())

    pcMovesIt(store, id)

    assertEquals("2026-12-09", db.items().find(id)!!.dueDate)
    assertEquals(listOf("2026-12-09T12:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun one_that_keeps_reminding_doesnt_either() = SyncDbTesting.withDatabase { db ->
    val (store, id) = fired(db, null, AfterDue.Again(LocalDateTime(2026, 12, 8, 15, 30)))
    assertEquals(listOf("2026-12-08T15:30:00"), db.reminders().forItem(id).map { it.remindAt })

    pcMovesIt(store, id)

    assertEquals(listOf("2026-12-09T12:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun a_repeating_item_that_moved_on_by_itself_doesnt_either() = SyncDbTesting.withDatabase { db ->
    val (store, id) = fired(db, "Week/1/", AfterDue.MoveOn)
    assertEquals("2026-12-15", db.items().find(id)!!.dueDate)
    assertEquals(HistoryAction.PAST, db.history().forItem(id).single().action)

    pcMovesIt(store, id)

    assertEquals("2026-12-09", db.items().find(id)!!.dueDate)
    assertEquals(listOf("2026-12-09T12:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun the_other_devices_still_hear_that_it_went_off() = SyncDbTesting.withDatabase { db ->
    val (store, id) = fired(db, null, AfterDue.Drop)
    val (_, record) = store.itemRecord(id)!!

    assertEquals("$START-0002-77d0e1aa", record.groups.getValue("schedule").stamp)
    assertEquals("$START-0002-77d0e1aa", db.one("SELECT hlc FROM sync_rows WHERE table_name = 'items'"))
    assertEquals(1, store.readFeed(pc, SyncCursor(store.epoch(), 1), 10, 1_000_000).records.size)
    assertFalse(db.items().find(id)!!.done)
  }

  private companion object {
    /** 2026-12-08 15:05 UTC, when sync was turned on. */
    const val START = 1796742300000L
  }
}
