package io.github.dl4p1n.waypoint.backup

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.SharedMigrations
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import io.github.dl4p1n.waypoint.sync.engine.VectorSchema
import io.github.dl4p1n.waypoint.sync.engine.rows
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

/**
 * The iPhone's backups (PhoneBackups and BackupSql) on SQLite bundled with the app, as the iPhone opens it: a round
 * trip, what's turned down, what's never in a file, sync's restore rule, and a file shaped as Android writes one.
 * Every row is made up.
 */
class PhoneBackupsTest {
  private val home = Files.createTempDirectory("waypoint-backup-test").toFile()
  private val driver = BundledSQLiteDriver()
  private var clock = Instant.parse("2026-12-08T14:05:09Z")
  private val opened = ArrayList<WaypointDatabase>()

  @AfterTest
  fun cleanUp() {
    opened.forEach { it.close() }
    home.deleteRecursively()
  }

  private fun database(name: String): WaypointDatabase =
    waypointDatabaseBuilder(DatabasePlace(File(home, name).apply { mkdirs() }.path)).build().also { opened += it }

  private fun backups(
    db: WaypointDatabase,
    madeBy: String = "ios",
    syncOn: Boolean = false,
    paired: Boolean = syncOn,
    oldest: Int = PhoneBackups.OLDEST,
    migrations: List<Migration> = SharedMigrations.ALL.toList(),
  ) =
    PhoneBackups(
      db = db,
      folder = File(home, "copies").path,
      workFolder = File(home, "work").path,
      disk = FileBackupDisk(),
      open = { driver.open(it) },
      prefs = MemoryKeyValues(),
      madeBy = madeBy,
      appVersion = "0.1",
      now = { clock },
      zone = { TimeZone.UTC },
      oldest = oldest,
      migrations = migrations,
      syncSchema = { if (syncOn) VectorSchema.schema else null },
      syncDevice = { if (paired) "77d0e1aa" else null },
    )

  /** The step up from the made older file: the titles get today's column name back. */
  private val olderToOurs =
    object : Migration(WaypointDatabase.VERSION - 1, WaypointDatabase.VERSION) {
      override fun migrate(connection: SQLiteConnection) = connection.execSQL("ALTER TABLE items RENAME COLUMN name TO title")
    }

  /** Makes a backup file the one an app an update back would have written: items' titles under an older column name. */
  private fun makeOlder(file: String) {
    driver.open(file).let { c ->
      c.execSQL("ALTER TABLE items RENAME COLUMN title TO name")
      c.execSQL("PRAGMA user_version = ${WaypointDatabase.VERSION - 1}")
      c.close()
    }
  }

  private suspend fun WaypointDatabase.seed() {
    exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up errand', 0, 0, '7b000000-0000-4000-8000-000000000001', '2026-12-01T10:00:00Z')")
    exec("INSERT INTO items (kind, title, done, canceled, due_date, uid, changed_at) VALUES ('Reminder', 'Made up call', 0, 0, '2026-12-09', '7b000000-0000-4000-8000-000000000002', '2026-12-01T10:00:00Z')")
    exec("INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES ('Made up note', 'Line one', '2026-12-01T10:00:00', '7b000000-0000-4000-8000-000000000003', '2026-12-01T10:00:00Z')")
    exec("INSERT INTO preferences (value, uid, changed_at) VALUES ('21.00', 'pref:hourly_rate', '2026-12-01T10:00:00Z')")
    exec("INSERT INTO preferences (value, uid, changed_at) VALUES ('made-up-setup', 'pref:teller_setup', '2026-12-01T10:00:00Z')")
  }

  private suspend fun WaypointDatabase.dump(): List<String> =
    write { sql ->
      listOf("items", "notes", "preferences").flatMap { table ->
        sql.rows("SELECT * FROM `$table` ORDER BY id").map { row -> "$table " + row.entries.joinToString { "${it.key}=${it.value}" } }
      }
    }

  private fun fileRows(path: String, query: String): List<String> =
    driver.open(path).let { c ->
      try {
        c.prepare(query).use { s -> buildList { while (s.step()) add(s.getText(0)) } }
      } finally {
        c.close()
      }
    }

  @Test
  fun a_backup_restores_to_the_same_rows() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val expected = db.dump().filterNot { "pref:teller_setup" in it }
    val backups = backups(db)
    val file = backups.backUp()
    assertEquals("waypoint-2026-12-08-140509.db", File(file).name)
    assertEquals(listOf("waypoint-backup", "1", "ios", WaypointDatabase.VERSION.toString(), "2026-12-08T14:05:09Z"), fileRows(file, "SELECT value FROM backup_info WHERE key IN ('format', 'format_version', 'made_by', 'schema_version', 'made_at') ORDER BY CASE key WHEN 'format' THEN 0 WHEN 'format_version' THEN 1 WHEN 'made_by' THEN 2 WHEN 'schema_version' THEN 3 ELSE 4 END"))
    assertEquals(listOf(WaypointDatabase.VERSION.toString()), fileRows(file, "PRAGMA user_version"))
    assertEquals(listOf("delete"), fileRows(file, "PRAGMA journal_mode"), "A plain journal, so any SQLite tool reads it")

    // Things change after the backup.
    db.exec("DELETE FROM items WHERE uid = '7b000000-0000-4000-8000-000000000001'")
    db.exec("UPDATE notes SET body = 'Changed later'")
    db.exec("INSERT INTO items (kind, title, done, canceled) VALUES ('Task', 'Made up later', 0, 0)")
    clock += 60.seconds

    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals("Tuesday, Dec 8 at 2:05 PM", choice.chosen.fromWhen)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals(expected, db.dump(), "Every row is back, with its id, uid and changed_at")
    assertTrue(db.one("SELECT count(*) FROM tombstones WHERE table_name = 'items'")!!.toInt() >= 1, "The row that went leaves a tombstone")
    assertEquals(listOf("waypoint-2026-12-08-140609-before-restore.db"), backups.copies.value.map { it.name }, "How things were is kept as a copy")
    backups.discardOutgoing(file)
    assertTrue(!File(file).exists())
  }

  @Test
  fun a_copy_on_the_phone_switches_back() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db)
    assertTrue(backups.backUpIfDue())
    assertTrue(!backups.backUpIfDue(), "Once a day")
    db.exec("DELETE FROM notes")
    val copy = backups.copies.value.single()
    val choice = backups.prepare(copy)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals("Made up note", db.one("SELECT title FROM notes"))
    assertEquals(2, backups.copies.value.size, "The copy restored stays, beside the one from before the restore")
  }

  @Test
  fun looking_through_several_backups_keeps_the_copy_from_before_the_first_restore() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db)
    assertTrue(backups.backUpIfDue())
    val older = backups.copies.value.single()
    clock += 60.seconds
    db.exec("INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES ('Made up lecture from today', 'Made up notes', '2026-12-08T14:06:00', '7b000000-0000-4000-8000-000000000009', '2026-12-08T14:06:00Z')")

    // The same older copy is looked at again and again, more times than before-restore copies are counted.
    repeat(BackupFormat.BEFORE_RESTORE_KEPT + 3) {
      clock += 60.seconds
      val choice = backups.prepare(older)
      assertIs<BackupChoice.Ready>(choice)
      assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    }

    val first = backups.copies.value.last { it.beforeRestore }
    assertEquals("waypoint-2026-12-08-140709-before-restore.db", first.name, "The copy from before the first restore is still there")
    clock += 60.seconds
    val back = backups.prepare(first)
    assertIs<BackupChoice.Ready>(back)
    assertEquals(BackupWords.RESTORED, backups.restore(back.chosen))
    assertEquals("Made up lecture from today", db.one("SELECT title FROM notes WHERE uid = '7b000000-0000-4000-8000-000000000009'"))
  }

  @Test
  fun a_chosen_file_that_is_gone_or_spoiled_by_the_time_restore_is_tapped_changes_nothing() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val before = db.dump()
    val backups = backups(db)
    val spoils =
      listOf<(File) -> Unit>(
        { it.delete() },
        { it.writeBytes(ByteArray(0)) },
        { it.writeBytes(it.readBytes().copyOf(3000)) },
        { file -> file.writeBytes(ByteArray(4096)) },
      )
    for (spoil in spoils) {
      val choice = backups.prepare(backups.backUp())
      assertIs<BackupChoice.Ready>(choice)
      // The phone cleared the app's temporary files while the question was up.
      spoil(File(choice.chosen.path))
      assertEquals(BackupWords.RESTORE_FAILED, backups.restore(choice.chosen))
      assertEquals(before, db.dump())
    }
  }

  @Test
  fun a_backup_from_an_older_app_is_brought_up_to_date_before_it_is_restored() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val expected = db.dump().filterNot { "pref:teller_setup" in it }
    val file = backups(db).backUp()
    makeOlder(file)
    val picked = File(file).readBytes()

    // Things change after the backup, and the app is updated.
    db.exec("DELETE FROM items")
    db.exec("INSERT INTO items (kind, title, done, canceled) VALUES ('Task', 'Made up later', 0, 0)")
    clock += 60.seconds
    val backups = backups(db, oldest = WaypointDatabase.VERSION - 1, migrations = listOf(olderToOurs))
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals(expected, db.dump())
    assertTrue(File(file).readBytes().contentEquals(picked), "The person's own file is never changed: only the copy of it is brought up to date")
    assertEquals(listOf((WaypointDatabase.VERSION - 1).toString()), fileRows(file, "PRAGMA user_version"))
  }

  @Test
  fun an_older_backup_that_cant_be_brought_up_to_date_changes_nothing() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val file = backups(db).backUp()
    makeOlder(file)
    db.exec("INSERT INTO items (kind, title, done, canceled) VALUES ('Task', 'Made up later', 0, 0)")
    val before = db.dump()
    clock += 60.seconds

    // The step fails partway: nothing is replaced, and no copy "before the restore" is left behind.
    val broken =
      object : Migration(WaypointDatabase.VERSION - 1, WaypointDatabase.VERSION) {
        override fun migrate(connection: SQLiteConnection) {
          connection.execSQL("ALTER TABLE items RENAME COLUMN name TO title")
          connection.execSQL("ALTER TABLE no_such_table ADD COLUMN made_up TEXT")
        }
      }
    val failing = backups(db, oldest = WaypointDatabase.VERSION - 1, migrations = listOf(broken))
    val choice = failing.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_FAILED, failing.restore(choice.chosen))
    assertEquals(before, db.dump())
    assertEquals(emptyList(), failing.copies.value)

    // No step for its version at all: it's turned down as older when it's picked, before any question.
    assertEquals(BackupChoice.Problem(BackupWords.OLDER), backups(db, oldest = WaypointDatabase.VERSION - 1, migrations = emptyList()).prepare(file))
    assertEquals(before, db.dump())
  }

  @Test
  fun the_steps_to_todays_version_are_found_in_order_or_not_at_all() {
    fun step(from: Int, to: Int) = object : Migration(from, to) { override fun migrate(connection: SQLiteConnection) = Unit }
    val all = listOf(step(3, 4), step(1, 2), step(2, 3), step(2, 4), step(4, 6))
    assertEquals(listOf(1 to 2, 2 to 4), BackupSql.steps(1, all, to = 4)?.map { it.startVersion to it.endVersion })
    assertEquals(listOf(2 to 3), BackupSql.steps(2, all, to = 3)?.map { it.startVersion to it.endVersion })
    assertEquals(emptyList(), BackupSql.steps(4, all, to = 4))
    assertNull(BackupSql.steps(4, all, to = 5), "A step that goes past today's version is no use")
    assertNull(BackupSql.steps(0, all, to = 4))
  }

  @Test
  fun a_file_from_a_newer_app_is_turned_down() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db)
    val file = backups.backUp()
    driver.open(file).let { it.execSQL("PRAGMA user_version = ${WaypointDatabase.VERSION + 1}"); it.close() }
    assertEquals(BackupChoice.Problem(BackupWords.NEWER), backups.prepare(file))

    val again = backups.backUp()
    driver.open(again).let { it.execSQL("UPDATE backup_info SET value = '2' WHERE key = 'format_version'"); it.close() }
    assertEquals(BackupChoice.Problem(BackupWords.NEWER), backups.prepare(again))
    assertEquals("Made up errand", db.one("SELECT title FROM items ORDER BY id LIMIT 1"), "Nothing changed")
  }

  @Test
  fun every_backup_an_iphone_could_have_made_is_still_taken() {
    // Every version an iPhone has had is taken, and has its steps up to today's among the shared migrations.
    val ours = setOf("room_master_table", "items", "item_history")
    assertEquals(SharedMigrations.FIRST_SHARED_VERSION, PhoneBackups.OLDEST)
    for (version in SharedMigrations.FIRST_SHARED_VERSION..WaypointDatabase.VERSION) {
      assertEquals(
        BackupVerdict.Ok(version, null),
        BackupFormat.checkTables(ours, emptyMap(), version, oldest = PhoneBackups.OLDEST),
        "An iPhone's own daily copy from version $version would be turned down as older after this update",
      )
      assertTrue(BackupSql.steps(version, SharedMigrations.ALL.toList()) != null, "No shared migrations lead from version $version to today's")
    }
  }

  @Test
  fun a_file_from_before_the_iphone_had_the_database_is_turned_down_there() {
    // Only Android ever made one, and only Android has the migrations from back then.
    val ours = setOf("room_master_table", "items", "item_history")
    val before = SharedMigrations.FIRST_SHARED_VERSION - 1
    assertEquals(BackupVerdict.Problem(BackupWords.OLDER), BackupFormat.checkTables(ours, emptyMap(), before, oldest = PhoneBackups.OLDEST))
    assertEquals(BackupVerdict.Ok(before, null), BackupFormat.checkTables(ours, emptyMap(), before), "Android migrates it")
  }

  @Test
  fun a_damaged_or_foreign_file_is_turned_down() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db)
    val garbage = File(home, "garbage.db").apply { writeBytes(ByteArray(4096) { (it * 31 + 7).toByte() }) }
    assertEquals(BackupChoice.Problem(BackupWords.NOT_A_BACKUP), backups.prepare(garbage.path))
    assertEquals(BackupChoice.Problem(BackupWords.NOT_A_BACKUP), backups.prepare(File(home, "not-there.db").path))

    val file = File(backups.backUp())
    val cut = File(home, "cut.db").apply { writeBytes(file.readBytes().copyOf(file.length().toInt() / 3)) }
    val verdict = backups.prepare(cut.path)
    assertTrue(verdict == BackupChoice.Problem(BackupWords.DAMAGED) || verdict == BackupChoice.Problem(BackupWords.NOT_A_BACKUP), "A file cut short: $verdict")

    val other = File(home, "other.db").path
    driver.open(other).let { it.execSQL("CREATE TABLE contacts (id INTEGER)"); it.close() }
    assertEquals(BackupChoice.Problem(BackupWords.NOT_A_BACKUP), backups.prepare(other))
    val pc = File(home, "pc.db").path
    driver.open(pc).let { c -> listOf("captures", "items", "item_history").forEach { c.execSQL("CREATE TABLE $it (id INTEGER)") }; c.close() }
    assertEquals(BackupChoice.Problem(BackupWords.FROM_THE_PC), backups.prepare(pc))
    assertEquals("2", db.one("SELECT count(*) FROM items"), "Nothing changed")
  }

  @Test
  fun preferences_that_never_leave_a_device_are_never_in_a_backup_nor_restored() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db)
    val file = backups.backUp()
    assertEquals(listOf("pref:hourly_rate"), fileRows(file, "SELECT uid FROM preferences ORDER BY uid"))
    // A file that has one anyway (made by hand, say) doesn't bring it in.
    driver.open(file).let { c -> for (uid in BackupFormat.NEVER_KEPT_UIDS) c.execSQL("INSERT INTO preferences (value, uid, changed_at) VALUES ('made-up', '$uid', '')"); c.close() }
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals(listOf("pref:hourly_rate"), db.write { it.rows("SELECT uid FROM preferences ORDER BY uid").map { r -> r["uid"] as String } })
  }

  @Test
  fun a_restore_keeps_this_phones_sync_identity_and_starts_a_new_epoch() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    SyncDbTesting.turnOn(db, "77d0e1aa", wall = clock.toEpochMilliseconds())
    val backups = backups(db, syncOn = true)
    val file = backups.backUp()
    db.exec("INSERT INTO items (kind, title, done, canceled, uid) VALUES ('Task', 'Made up after', 0, 0, '7b000000-0000-4000-8000-000000000009')")
    val epoch = db.one("SELECT epoch FROM sync_clock")
    clock += 60.seconds
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals("77d0e1aa", db.one("SELECT device FROM sync_clock"), "Still this phone, so the pairing holds")
    assertNotEquals(epoch, db.one("SELECT epoch FROM sync_clock"), "A new epoch, so the PC reads the feed again")
    assertNull(db.one("SELECT gone FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000001'"))
    assertTrue(db.one("SELECT gone FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000009'") != null, "What the backup doesn't hold is deleted everywhere")
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid = 'pref:teller_setup'"))
  }

  @Test
  fun a_restore_after_stop_syncing_deletes_nothing_elsewhere() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    SyncDbTesting.turnOn(db, "77d0e1aa", wall = clock.toEpochMilliseconds())
    // Stop syncing forgot the pairing, and left the change log in the database.
    val backups = backups(db, syncOn = true, paired = false)
    val file = backups.backUp()
    val stamp = db.one("SELECT hlc FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000001'")
    db.exec("INSERT INTO items (kind, title, done, canceled, uid) VALUES ('Task', 'Made up after', 0, 0, '7b000000-0000-4000-8000-000000000009')")
    clock += 60.seconds
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE gone IS NOT NULL"), "Nothing is sent as deleted when the phone pairs again")
    assertEquals(stamp, db.one("SELECT hlc FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000001'"), "What the backup holds keeps its stamps, so a newer change on the PC wins")
    assertNotEquals("77d0e1aa", db.one("SELECT device FROM sync_clock"))
  }

  @Test
  fun a_crafted_backup_cant_bring_in_a_setting_that_doesnt_sync() = runBlocking<Unit> {
    for (paired in listOf(true, false)) {
      val db = database("phone-$paired")
      db.seed()
      if (paired) SyncDbTesting.turnOn(db, "77d0e1aa", wall = clock.toEpochMilliseconds())
      val backups = backups(db, syncOn = true)
      val file = backups.backUp()
      val stamp = "1796745960000-0000-3f2a9c1b"
      fun held(uid: String) = """{"t":"preferences","u":"$uid","born":"$stamp","gone":null,"g":{"value":{"s":"$stamp","v":{"value":"planted"}}}}"""
      driver.open(file).let { c ->
        c.execSQL("INSERT INTO preferences (value, uid, changed_at) VALUES ('planted', 'pref:ai.base_url', '')")
        c.execSQL("INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('preferences', 'pref:discord_owner_id', '$stamp', '$stamp', '$stamp', 5, NULL)")
        c.execSQL("INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('preferences', 'pref:ai.mcp.enabled', '${held("pref:ai.mcp.enabled")}', NULL)")
        c.execSQL("INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('items', 'made-up', '${held("pref:notes_files_root")}', NULL)")
        c.close()
      }
      clock += 60.seconds
      val choice = backups.prepare(file)
      assertIs<BackupChoice.Ready>(choice)
      assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
      assertEquals(listOf("pref:hourly_rate"), db.write { it.rows("SELECT uid FROM preferences").map { r -> r["uid"] as String } })
      assertEquals("0", db.one("SELECT count(*) FROM sync_held"))
      val logged = db.write { it.rows("SELECT uid FROM sync_rows WHERE table_name = 'preferences'").map { r -> r["uid"] as String } }
      assertEquals(if (paired) listOf("pref:hourly_rate") else emptyList(), logged)
    }
  }

  @Test
  fun a_file_shaped_as_android_writes_one_restores_here() = runBlocking<Unit> {
    // Android's DatabaseCopy: the same tables, Room's record, user_version, backup_info with made_by android, and no
    // triggers. The other phone's database is the same shared WaypointDatabase.
    val android = database("android")
    android.seed()
    android.exec("INSERT INTO reminder_cards (item_id, shown_at, startable, held) VALUES (2, '2026-12-08T09:00:00', 1, 0)")
    val file = backups(android, madeBy = "android").backUp()
    assertEquals(listOf("android"), fileRows(file, "SELECT value FROM backup_info WHERE key = 'made_by'"))
    assertEquals(emptyList<String>(), fileRows(file, "SELECT name FROM sqlite_master WHERE type = 'trigger'"))
    val expected = android.dump().filterNot { "pref:teller_setup" in it }

    val iphone = database("iphone")
    iphone.exec("INSERT INTO items (kind, title, done, canceled) VALUES ('Task', 'Only on the iPhone', 0, 0)")
    val backups = backups(iphone)
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals(expected, iphone.dump())
    assertEquals("2", iphone.one("SELECT item_id FROM reminder_cards"), "The phone-only tables come too")

    // An older Android file with no backup_info, only Room's record, is still read as a phone backup.
    driver.open(file).let { it.execSQL("DROP TABLE backup_info"); it.close() }
    assertIs<BackupChoice.Ready>(backups.prepare(file).also { if (it is BackupChoice.Ready) backups.discard(it.chosen) })
  }
}
