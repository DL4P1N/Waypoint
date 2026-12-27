package io.github.dl4p1n.waypoint.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.MigrationTesting
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncRoomTesting
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A restore over damaged data. Rows can't be put back into a damaged file, and Android deletes a database the moment
 * one of Room's statements finds it damaged. So the damage is found first through a connection that deletes nothing,
 * the damaged file is kept as it is, and the restore is made ready as a new database that goes in at the next start
 * (WaitingRestore). The damage is rubbish written over the closed file, as a failing disk would. Every row is made up.
 */
@RunWith(AndroidJUnit4::class)
class DamagedRestoreTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val today = LocalDate.of(2026, 12, 8)
  private val now: LocalDateTime = today.atTime(14, 5, 9)
  private val made = Instant.parse("2026-12-08T22:05:09Z")
  private val live: File get() = context.getDatabasePath(NAME)
  private val waiting: File get() = WaitingRestore.file(context, live)
  private val picked = File(context.cacheDir, "damaged-test-picked.db")
  private lateinit var folder: File
  private lateinit var prefs: SharedPreferences
  private var settled = 0

  @Before
  fun start() {
    context.deleteDatabase(NAME)
    waiting.delete()
    picked.delete()
    folder = File(context.cacheDir, "damaged-test-copies").apply { deleteRecursively() }
    prefs = context.getSharedPreferences("damaged-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
  }

  @After
  fun end() {
    context.deleteDatabase(NAME)
    waiting.delete()
    picked.delete()
    folder.deleteRecursively()
    File(context.cacheDir, "damaged-test-blocked").delete()
  }

  private fun backups(db: WaypointDatabase, paired: Boolean = false, folder: File = this.folder) =
    Backups(
      context,
      db,
      Now { now },
      folder,
      prefs,
      instant = { made },
      zone = { ZoneOffset.UTC },
      afterRestore = { settled++ },
      syncSchema = { if (paired) SyncRoomTesting.schema else null },
      syncDevice = { if (paired) DEVICE else null },
    )

  private fun one(db: WaypointDatabase, sql: String): String? = MigrationTesting.rows(db.openHelper.readableDatabase, sql).firstOrNull()?.values?.firstOrNull()

  /**
   * A phone with a backup saved where the person picked, a row made after it, and then damage. The notes fill most
   * of the file, so rubbish in its middle ("notes") lands in them and nowhere else; "index" spoils one index of the
   * items instead, which leaves every row readable.
   */
  private suspend fun damagedPhone(damage: String, paired: Boolean = false) {
    val db = FileDatabase.open(context, NAME)
    val repo = TodoRepository(db, Now { now })
    repo.add(Item(0, ItemKind.Task, "Made up errand", today))
    val sql = db.openHelper.writableDatabase
    for (i in 1..80) {
      sql.execSQL(
        "INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES (?, ?, '2026-12-01T10:00:00', ?, '2026-12-01T10:00:00Z')",
        arrayOf("Made up filler $i", "made up ".repeat(700), "7c000000-0000-4000-8000-${i.toString().padStart(12, '0')}"),
      )
    }
    if (paired) SyncRoomTesting.turnOn(db, DEVICE.take(8), wall = made.toEpochMilli())
    backups(db, paired).backUpTo(Uri.fromFile(picked))
    repo.add(Item(0, ItemKind.Task, "Made up later errand", today))
    val index = one(db, "SELECT rootpage FROM sqlite_master WHERE type = 'index' AND tbl_name = 'items' ORDER BY name LIMIT 1")!!.toLong()
    // Everything is in the file itself before it's closed, so the rubbish isn't covered by an older page in the log.
    sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    db.close()
    RandomAccessFile(live, "rw").use { f ->
      when (damage) {
        "notes" -> {
          f.seek(live.length() / 2 / 4096 * 4096)
          f.write(ByteArray(4096 * 6) { (it * 31 + 7).toByte() })
        }
        "index" -> {
          f.seek((index - 1) * 4096)
          f.write(ByteArray(4096) { (it * 31 + 7).toByte() })
        }
      }
    }
  }

  @Test
  fun a_restore_over_damaged_data_keeps_it_as_it_was_and_goes_in_at_the_next_start() = runTest {
    damagedPhone("notes")
    assertEquals(Damage.ROWS, DatabaseCopy.damage(live))
    // Room's own connection never meets the damage here, or Android would delete the file.
    val db = FileDatabase.open(context, NAME, startEmpty = false)
    val backups = backups(db)

    val prepared = backups.prepare(Uri.fromFile(picked)) as Prepared.Ready
    assertEquals("It isn't called restored yet", BackupWords.RESTORE_WAITS, backups.restore(prepared.pending))
    assertEquals(0, settled)

    // The damaged database is kept file for file, and isn't offered as a copy to restore.
    val kept = File(folder, "waypoint-2026-12-08-140509-damaged.db")
    assertTrue(kept.exists())
    assertEquals(Damage.ROWS, DatabaseCopy.damage(kept))
    assertEquals(emptyList<String>(), backups.copies.value.map { it.name })
    // Nothing has changed yet: the damaged file is still the app's, and the restore waits outside Android's backup.
    assertEquals(Damage.ROWS, DatabaseCopy.damage(live))
    assertTrue(waiting.exists())
    assertEquals(context.noBackupFilesDir, waiting.parentFile)
    assertTrue(DatabaseCopy.whole(waiting))
    assertFalse(File(context.noBackupFilesDir, "restored").exists())
    db.close()

    // The next start: the restore goes in before the database is opened.
    assertTrue(WaitingRestore.putInPlace(context, NAME))
    assertFalse(waiting.exists())
    assertFalse("Once in, a start changes nothing more", WaitingRestore.putInPlace(context, NAME))
    val restored = FileDatabase.open(context, NAME, startEmpty = false)
    try {
      assertEquals(listOf("Made up errand"), MigrationTesting.rows(restored.openHelper.readableDatabase, "SELECT title FROM items ORDER BY id").map { it["title"] })
      assertEquals("80", one(restored, "SELECT count(*) FROM notes"))
      assertEquals("The damage is gone with the old file", Damage.NONE, DatabaseCopy.damage(live))
      // What follows a restore runs once the app is up, once.
      val next = backups(restored)
      next.finishRestore(putInPlace = true)
      next.finishRestore()
      assertEquals(1, settled)
      assertTrue("Copies work again", next.backUpIfDue())
    } finally {
      restored.close()
    }
  }

  @Test
  fun a_paired_phones_restore_over_damaged_data_follows_syncs_restore_rule() = runTest {
    damagedPhone("notes", paired = true)
    val db = FileDatabase.open(context, NAME, startEmpty = false)
    val backups = backups(db, paired = true)
    val prepared = backups.prepare(Uri.fromFile(picked)) as Prepared.Ready
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(prepared.pending))
    db.close()

    assertTrue(WaitingRestore.putInPlace(context, NAME))
    val restored = FileDatabase.open(context, NAME, startEmpty = false)
    try {
      assertEquals("Still this phone, so the pairing holds", DEVICE.take(8), one(restored, "SELECT device FROM sync_clock"))
      assertNotEquals("A new epoch, so the PC reads the feed again", "QEFCQ0RFRkdISUpLTE1OTw", one(restored, "SELECT epoch FROM sync_clock"))
      assertNull("What the backup holds is live", one(restored, "SELECT gone FROM sync_rows WHERE table_name = 'items' AND uid = (SELECT uid FROM items WHERE title = 'Made up errand')"))
      assertEquals("What the backup doesn't hold, and sync knew of in the damaged data, is deleted everywhere", "1", one(restored, "SELECT count(*) FROM sync_rows WHERE table_name = 'items' AND gone IS NOT NULL"))
      assertNotNull("The change log's triggers are in the new file", one(restored, "SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_log_items_%'"))
    } finally {
      restored.close()
    }
  }

  @Test
  fun damage_that_leaves_every_row_readable_gets_the_usual_copy_and_goes_in_at_the_next_start() = runTest {
    damagedPhone("index")
    assertEquals(Damage.WRITES, DatabaseCopy.damage(live))
    val db = FileDatabase.open(context, NAME, startEmpty = false)
    val backups = backups(db)
    val prepared = backups.prepare(Uri.fromFile(picked)) as Prepared.Ready
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(prepared.pending))
    assertEquals("Every row could be read, so the copy is a real one", listOf("waypoint-2026-12-08-140509-before-restore.db"), backups.copies.value.map { it.name })
    assertEquals(emptyList<String>(), folder.list().orEmpty().filter { BackupFormat.DAMAGED_COPY in it })
    db.close()

    assertTrue(WaitingRestore.putInPlace(context, NAME))
    val restored = FileDatabase.open(context, NAME, startEmpty = false)
    try {
      assertEquals(listOf("Made up errand"), MigrationTesting.rows(restored.openHelper.readableDatabase, "SELECT title FROM items ORDER BY id").map { it["title"] })
      assertEquals(Damage.NONE, DatabaseCopy.damage(live))
    } finally {
      restored.close()
    }
  }

  @Test
  fun damaged_data_that_cant_be_kept_stops_the_restore_with_nothing_changed() = runTest {
    damagedPhone("notes")
    // Where the copies go is taken by a file, so nothing can be kept there.
    val blocked = File(context.cacheDir, "damaged-test-blocked").apply { writeText("made up") }
    val db = FileDatabase.open(context, NAME, startEmpty = false)
    val backups = backups(db, folder = blocked)
    val prepared = backups.prepare(Uri.fromFile(picked)) as Prepared.Ready
    assertEquals(BackupWords.RESTORE_FAILED, backups.restore(prepared.pending))
    assertFalse(waiting.exists())
    assertEquals("The damaged file is still there, as it was", Damage.ROWS, DatabaseCopy.damage(live))
    db.close()
    assertFalse(WaitingRestore.putInPlace(context, NAME))
  }

  @Test
  fun a_whole_database_is_not_called_damaged() = runTest {
    val db = FileDatabase.open(context, NAME)
    try {
      TodoRepository(db, Now { now }).add(Item(0, ItemKind.Task, "Made up errand", today))
      assertEquals(Damage.NONE, DatabaseCopy.damage(live))
      assertEquals(Damage.NONE, DatabaseCopy.damage(File(context.cacheDir, "damaged-test-not-there.db")))
    } finally {
      db.close()
    }
  }

  private companion object {
    const val NAME = "damaged-restore-test.db"
    const val DEVICE = "77d0e1aa-made-up-device"
  }
}
