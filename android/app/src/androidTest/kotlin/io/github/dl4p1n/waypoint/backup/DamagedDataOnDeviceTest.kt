package io.github.dl4p1n.waypoint.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.data.KeepsDamagedData
import io.github.dl4p1n.waypoint.data.MigrationTesting
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Damage met outside a restore. Android deletes a database the moment one of its statements finds it damaged, and
 * the app goes on with an empty one. KeepsDamagedData keeps the damaged file first, once, and has the user told; a
 * file that can't be kept is left where it is. The damage is rubbish written over the closed file, as a failing disk
 * would. Every row is made up.
 */
@RunWith(AndroidJUnit4::class)
class DamagedDataOnDeviceTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val now: LocalDateTime = LocalDateTime.of(2026, 12, 8, 14, 5, 9)
  private val live: File get() = context.getDatabasePath(NAME)
  private val place: File get() = context.noBackupFilesDir
  private val rubbish = ByteArray(4096 * 24) { (it * 31 + 7).toByte() }
  private val emptied = AtomicInteger()
  private lateinit var folder: File
  private lateinit var blocked: File

  @Before
  fun start() {
    context.deleteDatabase(NAME)
    folder = File(context.cacheDir, "damaged-data-test-copies").apply { deleteRecursively() }
    blocked = File(context.cacheDir, "damaged-data-test-blocked").apply { deleteRecursively() }
    DamagedData.restored(place)
    WaitingRestore.file(context, live).delete()
  }

  @After
  fun end() {
    context.deleteDatabase(NAME)
    folder.deleteRecursively()
    blocked.deleteRecursively()
    DamagedData.restored(place)
    WaitingRestore.file(context, live).delete()
  }

  private fun open(folder: File = this.folder): WaypointDatabase =
    FileDatabase.open(context, NAME, startEmpty = false, damage = KeepsDamagedData(context, folder, { now }) { emptied.incrementAndGet() })

  private fun count(db: WaypointDatabase, table: String): Int =
    MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT count(*) AS n FROM `$table`").single().getValue("n")!!.toInt()

  /** Reads every note, body and all, as a page showing them would. */
  private fun readNotes(db: WaypointDatabase) = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM notes ORDER BY rowid").size

  /** Where the rubbish goes: near the end of the file, which the notes, added last, fill. */
  private fun spoiledAt() = (live.length() / 4096 - 40) * 4096

  /**
   * A phone with an errand and a file full of notes, and then rubbish over some of the notes in the closed file. With
   * [atOpening] the rubbish is over the start of the list of tables instead, which SQLite meets as it opens the file.
   */
  private fun damagedPhone(atOpening: Boolean = false) {
    val db = open()
    val sql = db.openHelper.writableDatabase
    sql.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up errand', 0, 0, '7d000000-0000-4000-8000-000000000001', '2026-12-01T10:00:00Z')")
    for (i in 1..80) {
      sql.execSQL(
        "INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES (?, ?, '2026-12-01T10:00:00', ?, '2026-12-01T10:00:00Z')",
        arrayOf("Made up filler $i", "made up ".repeat(700), "7d000000-0000-4000-8000-${(100 + i).toString().padStart(12, '0')}"),
      )
    }
    // Everything is in the file itself before it's closed, so the rubbish isn't covered by an older page in the log.
    sql.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    db.close()
    RandomAccessFile(live, "rw").use { f ->
      if (atOpening) {
        // Page 1's own header, after the 100 bytes that say it's a database at all.
        f.seek(100)
        f.write(rubbish, 0, 8)
      } else {
        f.seek(spoiledAt())
        f.write(rubbish)
      }
    }
  }

  private fun meetsDamage(db: WaypointDatabase): Boolean =
    try {
      readNotes(db)
      false
    } catch (_: SQLiteDatabaseCorruptException) {
      true
    }

  @Test
  fun damaged_data_is_kept_before_the_app_begins_again_empty_and_the_user_is_still_to_be_told() {
    damagedPhone()
    val at = spoiledAt()

    val db = open()
    assertTrue("Reading the notes meets the damage", meetsDamage(db))
    db.close()

    val kept = File(folder, "waypoint-2026-12-08-140509-damaged.db")
    assertTrue("The damaged file is kept under the name a restore gives it: ${folder.list()?.toList()}", kept.exists())
    assertArrayEquals("As it was, rubbish and all", rubbish, kept.readBytes().copyOfRange(at.toInt(), at.toInt() + rubbish.size))
    assertEquals(emptyList<BackupCopy>(), BackupFiles.copies(folder.list()!!.toList()))
    assertEquals(1, emptied.get())
    assertTrue(DamagedData.toTell(place))
    assertEquals(now, DamagedData.emptiedAt(place))

    // The app goes on with an empty database, which works, and nothing more is kept or said.
    val next = open()
    assertEquals(0, count(next, "items"))
    assertEquals(0, readNotes(next))
    next.openHelper.writableDatabase.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up new errand', 0, 0, '7d000000-0000-4000-8000-000000000002', '2026-12-08T10:00:00Z')")
    assertEquals(1, count(next, "items"))
    next.close()
    assertEquals(listOf(kept.name), folder.list()!!.filter { it.endsWith(".db") })
    assertEquals(1, emptied.get())
  }

  @Test
  fun damage_met_while_opening_is_kept_too_and_the_app_opens_empty() {
    damagedPhone(atOpening = true)
    val damaged = live.readBytes()

    val db = open()
    assertEquals(0, count(db, "items"))
    assertEquals(0, readNotes(db))
    db.close()

    assertArrayEquals(damaged, File(folder, "waypoint-2026-12-08-140509-damaged.db").readBytes())
    assertEquals(1, folder.list()!!.count { it.endsWith("-damaged.db") })
    assertEquals(1, emptied.get())
    assertTrue(DamagedData.toTell(place))
  }

  @Test
  fun damage_met_while_opening_that_cant_be_kept_leaves_the_file_for_a_later_start() {
    damagedPhone(atOpening = true)
    val damaged = live.readBytes()
    blocked.writeText("not a folder")

    val db = open(folder = blocked)
    assertTrue("It can't open, and says so", runCatching { count(db, "items") }.isFailure)
    runCatching { db.close() }
    assertArrayEquals("The only copy is never deleted", damaged, live.readBytes())
    assertEquals(0, emptied.get())

    // Once there's room again.
    val later = open()
    assertEquals(0, count(later, "items"))
    later.close()
    assertEquals(1, folder.list()!!.count { it.endsWith("-damaged.db") })
    assertEquals(1, emptied.get())
  }

  @Test
  fun damaged_data_that_cant_be_kept_is_left_where_it_is() {
    damagedPhone()
    val size = live.length()
    val at = spoiledAt().toInt()
    // The backups folder can't be made: something else has its name.
    blocked.writeText("not a folder")

    val db = open(folder = blocked)
    assertTrue("Reading the notes meets the damage", meetsDamage(db))
    assertTrue("And again: it's still there", meetsDamage(db))
    db.close()

    assertTrue("The only copy is never deleted", live.exists())
    // Opening it sets the triggers up again, which writes a little, so what was damaged is looked at.
    assertArrayEquals(rubbish, live.readBytes().copyOfRange(at, at + rubbish.size))
    assertTrue(live.length() >= size)
    assertEquals(0, emptied.get())
    assertFalse(DamagedData.toTell(place))
    assertNull(DamagedData.emptiedAt(place))

    // Once it can be kept, it is, once, and the app begins again empty.
    val later = open()
    assertTrue(meetsDamage(later))
    later.close()
    assertEquals(1, folder.list()!!.count { it.endsWith("-damaged.db") })
    assertEquals(1, emptied.get())
    val next = open()
    assertEquals(0, count(next, "items"))
    next.close()
  }

  @Test
  fun a_whole_database_is_never_touched_and_a_restore_waiting_needs_no_telling() {
    // No damage: nothing is kept, said or deleted, whatever is read.
    val db = open()
    db.openHelper.writableDatabase.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up errand', 0, 0, '7d000000-0000-4000-8000-000000000003', '2026-12-01T10:00:00Z')")
    assertEquals(0, readNotes(db))
    db.close()
    assertNull(folder.list())
    assertEquals(0, emptied.get())

    // Damage met while a restore waits for the next start: the file is kept, but the restore already brings
    // everything back and has said so, so the user isn't told to restore again.
    context.deleteDatabase(NAME)
    damagedPhone()
    WaitingRestore.file(context, live).writeText("a restore made ready")
    val damaged = open()
    assertTrue(meetsDamage(damaged))
    damaged.close()
    assertEquals(1, folder.list()!!.count { it.endsWith("-damaged.db") })
    assertFalse(DamagedData.toTell(place))
  }

  private companion object {
    const val NAME = "damaged-data-test.db"
  }
}
