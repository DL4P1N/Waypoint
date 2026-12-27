package io.github.dl4p1n.waypoint.backup

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.MigrationTesting
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Back up, change things, restore: everything comes back as it was, uids and all, and nothing else is touched. */
@RunWith(AndroidJUnit4::class)
class BackupRoundTripTest {
  @get:Rule val migrations = MigrationTesting.helper()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val today = LocalDate.of(2026, 12, 8)
  private var now: LocalDateTime = today.atTime(14, 5, 9)
  private val made = Instant.parse("2026-12-08T22:05:09Z")
  private lateinit var db: WaypointDatabase
  private lateinit var repo: TodoRepository
  private lateinit var backups: Backups
  private lateinit var folder: File
  private var rearmed = 0

  @Before
  fun open() {
    db = FileDatabase.open(context, NAME)
    DamagedData.restored(context.noBackupFilesDir)
    repo = TodoRepository(db, Now { now })
    folder = File(context.cacheDir, "backup-test-copies").apply { deleteRecursively() }
    val prefs = context.getSharedPreferences("backup-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    backups = Backups(context, db, Now { now }, folder, prefs, instant = { made }, zone = { ZoneOffset.UTC }, afterRestore = { rearmed++ })
  }

  @After
  fun close() {
    db.close()
    context.deleteDatabase(NAME)
    folder.deleteRecursively()
    DamagedData.restored(context.noBackupFilesDir)
  }

  private fun rows(table: String): List<Map<String, String?>> =
    MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT * FROM `$table` ORDER BY rowid")

  /** Every table a restore puts back, apart from the tombstones, which a restore adds to. */
  private fun everything() = (DatabaseCopy.restoredTables(tableNames()) - "tombstones").associateWith(::rows)

  private fun tableNames(): Set<String> =
    MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata'")
      .mapNotNull { it["name"] }
      .toSet()

  /**
   * Gives every table that's still empty one made-up row, so each table, the ones added later included, is really
   * round-tripped. A new uid and changed_at come from the triggers, as for any new row.
   */
  private fun fillEveryTable() {
    val sql = db.openHelper.writableDatabase
    for (table in everything().filterValues { it.isEmpty() }.keys) {
      val row = ContentValues()
      val columns = MigrationTesting.rows(sql, "PRAGMA table_info(`$table`)")
      for (column in columns) {
        val name = column["name"]!!
        val type = column["type"].orEmpty().uppercase()
        when {
          column["pk"] != "0" && type == "INTEGER" -> Unit
          name == "uid" || name == "changed_at" -> row.put(name, "")
          column["notnull"] == "0" -> Unit
          type == "INTEGER" -> row.put(name, 1L)
          type == "REAL" -> row.put(name, 1.5)
          else -> row.put(name, "Made up $name")
        }
      }
      if (row.size() == 0) sql.execSQL("INSERT INTO `$table` DEFAULT VALUES") else sql.insert("`$table`", SQLiteDatabase.CONFLICT_ABORT, row)
    }
  }

  private suspend fun fillIn() {
    val call = repo.add(Item(0, ItemKind.Reminder, "Call the made up dentist", today, LocalTime.of(15, 0)))
    val plants = repo.add(Item(0, ItemKind.Task, "Water the made up plants", today, recurrence = Recurrence(RecurrenceUnit.Day)))
    val laundry = repo.add(Item(0, ItemKind.Task, "Fold the laundry", today))
    repo.finish(plants.id)
    repo.finish(laundry.id)
    repo.rename(call.id, "Call the made up dentist back")
    fillEveryTable()
  }

  /** Writes a copy into the phone's copies, as the daily one does, and returns it. */
  private fun copyNow(): BackupCopy {
    folder.mkdirs()
    val name = BackupFiles.name(now)
    DatabaseCopy.write(db, File(folder, name), made, "test")
    return BackupFiles.parse(name)!!
  }

  private suspend fun restore(copy: BackupCopy): String {
    val prepared = backups.prepare(copy)
    assertTrue("$prepared", prepared is Prepared.Ready)
    return backups.restore((prepared as Prepared.Ready).pending)
  }

  private fun uidOf(id: Long): String = rows("items").first { it["id"] == id.toString() }["uid"]!!

  @Test
  fun a_restore_brings_back_every_row_with_its_uid_and_changed_at() = runTest {
    fillIn()
    val before = everything()
    // Every table has rows, so each one is really checked, and every synced row has its uid and changed_at.
    for (table in Sync.TABLES + "reminder_cards" + "after_this") assertTrue("$table is restored", table in before)
    for ((table, tableRows) in before) assertTrue("$table has no rows", tableRows.isNotEmpty())
    assertTrue(Sync.TABLES.flatMap(before::getValue).all { !it["uid"].isNullOrEmpty() && !it["changed_at"].isNullOrEmpty() })
    val copy = copyNow()

    // Change things after the copy: add one, and delete another.
    now = now.plusHours(1)
    val added = repo.add(Item(0, ItemKind.Task, "Pick up made up stamps", today))
    val addedUid = uidOf(added.id)
    val call = before.getValue("items").first { it["title"]!!.startsWith("Call") }["id"]!!.toLong()
    repo.delete(call)
    assertNotEquals(before, everything())

    assertEquals(BackupWords.RESTORED, restore(copy))

    assertEquals(before, everything())
    // The row the restore took away left a tombstone, as any delete does, so sync will pass it on.
    val tombstones = MigrationTesting.rows(db.openHelper.readableDatabase, "SELECT uid FROM tombstones WHERE table_name = 'items'")
    assertTrue(tombstones.any { it["uid"] == addedUid })
    assertEquals(1, rearmed)
  }

  @Test
  fun the_restored_data_works_as_before() = runTest {
    fillIn()
    val copy = copyNow()
    now = now.plusHours(1)
    val added = repo.add(Item(0, ItemKind.Task, "Pick up made up stamps", today))

    restore(copy)

    assertEquals(null, repo.find(added.id))
    // Ids go on from the restored ones, and the triggers still give new rows their uid.
    val next = repo.add(Item(0, ItemKind.Task, "Made up errand", today))
    assertFalse(uidOf(next.id).isEmpty())
    // A done item still reopens from its restored History.
    val folded = rows("items").first { it["title"] == "Fold the laundry" }["id"]!!.toLong()
    assertTrue(repo.reopen(folded))
  }

  @Test
  fun the_file_says_what_it_is() = runTest {
    fillIn()
    val copy = copyNow()
    SQLiteDatabase.openDatabase(File(folder, copy.name).path, null, SQLiteDatabase.OPEN_READONLY).use { file ->
      assertEquals(WaypointDatabase.VERSION, file.version)
      val info = file.rawQuery("SELECT key, value FROM backup_info", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
      assertEquals("waypoint-backup", info["format"])
      assertEquals("1", info["format_version"])
      assertEquals("android", info["made_by"])
      assertEquals(WaypointDatabase.VERSION.toString(), info["schema_version"])
      assertEquals("2026-12-08T22:05:09Z", info["made_at"])
      val uids = file.rawQuery("SELECT uid FROM items ORDER BY id", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
      assertEquals(rows("items").map { it["uid"] }, uids)
      // No triggers go along: the app puts its own in place when it opens.
      assertEquals(0, file.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger'", null).use { it.moveToFirst(); it.getInt(0) })
    }
    // A plain journal, not WAL (byte 18 of the header is 1), so the one file is the whole backup.
    assertEquals(1, File(folder, copy.name).readBytes()[18].toInt())
    assertFalse(File(folder, copy.name + "-wal").exists())
    assertEquals(BackupCheck.Ok(WaypointDatabase.VERSION, made), DatabaseCopy.check(File(folder, copy.name)))
  }

  @Test
  fun a_restore_saves_how_things_were_first() = runTest {
    fillIn()
    val copy = copyNow()
    now = now.plusMinutes(5)
    repo.add(Item(0, ItemKind.Task, "Pick up made up stamps", today))
    val withStamps = everything()

    restore(copy)

    val safety = backups.copies.value.single { it.beforeRestore }
    assertEquals(now, safety.at)
    // Restoring the safety copy undoes the restore.
    assertEquals(BackupWords.RESTORED, restore(safety))
    assertEquals(withStamps, everything())
  }

  @Test
  fun back_up_now_writes_to_the_picked_file() = runTest {
    fillIn()
    val picked = File(context.cacheDir, "picked-backup.db").apply { delete() }

    val name = backups.backUpTo(Uri.fromFile(picked))

    assertEquals(backups.suggestedName(), name)
    assertTrue(DatabaseCopy.check(picked) is BackupCheck.Ok)
    picked.delete()
  }

  @Test
  fun a_backup_gone_or_spoiled_by_the_time_restore_is_tapped_changes_nothing() = runTest {
    fillIn()
    backups.backUpIfDue()
    val before = everything()
    for (spoil in listOf<(File) -> Unit>({ it.delete() }, { it.writeBytes(ByteArray(0)) }, { it.writeBytes(it.readBytes().copyOf(3000)) })) {
      val prepared = backups.prepare(backups.copies.value.first()) as Prepared.Ready
      spoil(prepared.pending.file)
      assertEquals(BackupWords.RESTORE_FAILED, backups.restore(prepared.pending))
      assertEquals(before, everything())
    }
    assertEquals(0, rearmed)
    assertEquals("Nothing was replaced, so there's no copy from before", 1, backups.copies.value.size)
  }

  @Test
  fun a_picked_file_is_checked_and_restored() = runTest {
    fillIn()
    val before = everything()
    val picked = File(context.cacheDir, "picked-backup.db").apply { delete() }
    backups.backUpTo(Uri.fromFile(picked))
    repo.add(Item(0, ItemKind.Task, "Pick up made up stamps", today))

    val prepared = backups.prepare(Uri.fromFile(picked)) as Prepared.Ready
    assertEquals("Tuesday, Dec 8 at 10:05 PM", prepared.pending.fromWhen)
    assertEquals(BackupWords.RESTORED, backups.restore(prepared.pending))
    assertEquals(before, everything())
    picked.delete()
  }

  @Test
  fun files_that_are_not_backups_change_nothing() = runTest {
    fillIn()
    val before = everything()
    val text = File(context.cacheDir, "not-a-backup.db").apply { writeText("Shopping: made up milk, made up bread") }
    assertEquals(Prepared.Problem(BackupWords.NOT_A_BACKUP), backups.prepare(Uri.fromFile(text)))

    val other = File(context.cacheDir, "other.db").apply { delete() }
    SQLiteDatabase.openOrCreateDatabase(other, null).use { it.execSQL("CREATE TABLE contacts (name TEXT)") }
    assertEquals(Prepared.Problem(BackupWords.NOT_A_BACKUP), backups.prepare(Uri.fromFile(other)))

    val pc = File(context.cacheDir, "pc.db").apply { delete() }
    SQLiteDatabase.openOrCreateDatabase(pc, null).use {
      for (table in listOf("captures", "items", "item_history")) it.execSQL("CREATE TABLE $table (id INTEGER)")
    }
    assertEquals(Prepared.Problem(BackupWords.FROM_THE_PC), backups.prepare(Uri.fromFile(pc)))

    // A file that's gone was never looked at, so it isn't called "not a backup".
    assertEquals(Prepared.Problem(BackupWords.CANT_COPY), backups.prepare(Uri.fromFile(File(context.cacheDir, "missing.db"))))
    assertEquals(before, everything())
    assertTrue(backups.copies.value.isEmpty())
    listOf(text, other, pc).forEach(DatabaseCopy::deleteWithJournal)
  }

  @Test
  fun a_backup_from_the_first_version_is_brought_up_to_date() = runTest {
    val old = "backup-test-v1.db"
    context.deleteDatabase(old)
    migrations.createDatabase(old, 1).apply {
      execSQL("INSERT INTO items (id, kind, title, due_date, done, canceled) VALUES (1, 'Task', 'Made up old errand', '2026-11-02', 0, 0)")
      execSQL("INSERT INTO item_history (id, happened_at, action, item_id, kind, title, hidden) VALUES (1, '2026-11-01T09:00:00', 'Done', 1, 'Task', 'Made up old errand', 0)")
      close()
    }
    folder.mkdirs()
    val name = BackupFiles.name(now.minusDays(30))
    context.getDatabasePath(old).copyTo(File(folder, name))
    context.deleteDatabase(old)
    fillIn()

    assertEquals(BackupWords.RESTORED, restore(BackupFiles.parse(name)!!))

    val items = rows("items")
    assertEquals(listOf("Made up old errand"), items.map { it["title"] })
    assertFalse(items.single()["uid"].isNullOrEmpty())
    assertFalse(rows("item_history").single()["uid"].isNullOrEmpty())
  }

  @Test
  fun the_daily_copy_is_made_once_a_day_while_it_is_on() = runTest {
    fillIn()
    assertTrue(backups.backUpIfDue())
    now = now.plusHours(3)
    assertFalse(backups.backUpIfDue())
    assertEquals(1, backups.copies.value.size)

    now = now.plusDays(1)
    backups.setDaily(false)
    assertFalse(backups.backUpIfDue())
    backups.setDaily(true)
    assertTrue(backups.backUpIfDue())
    assertEquals(2, backups.copies.value.size)
  }

  @Test
  fun old_daily_copies_are_cleared_out() = runTest {
    folder.mkdirs()
    for (week in 0L until 20L) DatabaseCopy.write(db, File(folder, BackupFiles.name(now.minusWeeks(week + 1))), made, "test")
    val fresh = Backups(context, db, Now { now }, folder, context.getSharedPreferences("backup-test", Context.MODE_PRIVATE), instant = { made })
    assertTrue(fresh.backUpIfDue())
    assertEquals(BackupFiles.KEPT, fresh.copies.value.size)
  }

  @Test
  fun copies_from_before_damage_emptied_the_app_stay_until_a_restore_goes_in() = runTest {
    folder.mkdirs()
    for (week in 0L until 20L) DatabaseCopy.write(db, File(folder, BackupFiles.name(now.minusWeeks(week + 1))), made, "test")
    // The app's data was damaged an hour ago, and it began again empty (DamagedData).
    DamagedData.emptied(context.noBackupFilesDir, now.minusHours(1))
    val fresh = Backups(context, db, Now { now }, folder, context.getSharedPreferences("backup-test", Context.MODE_PRIVATE), instant = { made })

    assertTrue(fresh.backUpIfDue())
    assertEquals("Today's copy of the empty database pushes none of them out", 21, fresh.copies.value.size)

    // A restore puts back what the damage took, and the usual rules are back with the next day's copy.
    val oldest = fresh.prepare(fresh.copies.value.last()) as Prepared.Ready
    assertEquals(BackupWords.RESTORED, fresh.restore(oldest.pending))
    assertNull(DamagedData.emptiedAt(context.noBackupFilesDir))
    assertFalse(DamagedData.toTell(context.noBackupFilesDir))
    now = now.plusDays(1)
    assertTrue(fresh.backUpIfDue())
    assertEquals(BackupFiles.KEPT, fresh.copies.value.count { !it.beforeRestore })
  }

  private companion object {
    const val NAME = "backup-test.db"
  }
}
