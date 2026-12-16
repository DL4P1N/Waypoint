package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

/** A change on a paired phone: a sync soon, and a change seen in a sync's quiet checked again once it's over. */
class SyncOnChangeTest {
  private var quiet = false
  private var unsent = false
  private var waiting = false
  private var soon = 0

  private fun CoroutineScope.watch(unsent: suspend () -> Boolean = { this@SyncOnChangeTest.unsent }) =
    SyncOnChange(this, { quiet }, unsent, { soon++ }, { waiting }, checkMs = 10)

  /** Waits for [count] syncs, up to 2 s: a busy test machine (an iPhone simulator on CI) can take longer than one check. */
  private suspend fun awaitSoon(count: Int) {
    repeat(200) {
      if (soon >= count) return
      delay(10)
    }
  }

  @Test
  fun a_change_outside_the_quiet_syncs_soon() = runBlocking<Unit> {
    watch().changed()
    assertEquals(1, soon)
  }

  @Test
  fun a_change_made_during_a_sync_is_sent_once_the_quiet_is_over() = runBlocking<Unit> {
    val watch = watch()
    quiet = true
    unsent = true
    // A burst of changes while the sync runs is one check, and one sync.
    repeat(3) { watch.changed() }
    delay(50)
    assertEquals(0, soon, "Nothing starts while the sync is still quiet")
    quiet = false
    awaitSoon(1)
    assertEquals(1, soon)
  }

  @Test
  fun what_a_sync_merged_in_starts_no_other_sync() = runBlocking<Unit> {
    val watch = watch()
    quiet = true
    unsent = false
    watch.changed()
    quiet = false
    delay(80)
    assertEquals(0, soon)
  }

  @Test
  fun a_sync_already_waiting_isnt_put_off() = runBlocking<Unit> {
    val watch = watch()
    quiet = true
    unsent = true
    waiting = true
    watch.changed()
    quiet = false
    delay(80)
    assertEquals(0, soon)
  }

  @Test
  fun a_check_that_cant_read_the_log_starts_nothing() = runBlocking<Unit> {
    val watch = watch { error("made up failure") }
    quiet = true
    watch.changed()
    quiet = false
    delay(80)
    assertEquals(0, soon)
  }

  /** On the real database: rows a merge wrote carry the PC's via and never count, so they can't loop. */
  @Test
  fun merged_rows_dont_count_and_an_edit_here_does() = SyncDbTesting.withDatabase { db ->
    val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
    val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
    val now = Instant.parse("2026-12-08T16:05:00Z")
    val store = RoomSyncStore(db, VectorSchema.schema, MemorySyncIdentity(phone), zone = { TimeZone.UTC }, privateRows = MemoryPrivateRows()) {}
    db.exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up thing here', 0, 0, '7a000000-0000-4000-8000-000000000041', '')")
    store.turnOn(now)
    // What the last sync could send: everything up to now.
    val sent = store.localChangeSeq()
    runBlocking {
      val watch = watch { store.localChangeSeq() > sent }
      quiet = true
      store.stage(pc, listOf(madeUpItem("7a000000-0000-4000-8000-000000000042", "Made up thing from the PC", "1796745960000-0000-3f2a9c1b")))
      assertNull(store.mergeStaged(pc, SyncCursor("pc-epoch", 1), now).refused)
      watch.changed()
      quiet = false
      delay(80)
      assertEquals(0, soon, "What the merge wrote isn't a change to send")
      quiet = true
      db.exec("UPDATE items SET title = 'Made up thing here, changed' WHERE uid = '7a000000-0000-4000-8000-000000000041'")
      watch.changed()
      quiet = false
      awaitSoon(1)
      assertEquals(1, soon, "An edit made in the quiet is sent after it")
    }
  }
}
