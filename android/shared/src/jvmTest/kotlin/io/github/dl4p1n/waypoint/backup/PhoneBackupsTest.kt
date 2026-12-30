package io.github.dl4p1n.waypoint.backup

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.sqlite.SQLiteException
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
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
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    disk: BackupDisk = FileBackupDisk(),
    open: (String) -> SQLiteConnection = { driver.open(it) },
    prefs: KeyValues = MemoryKeyValues(),
    live: String? = null,
    afterRestore: suspend () -> Unit = {},
  ) =
    PhoneBackups(
      db = db,
      folder = File(home, "copies").path,
      workFolder = File(home, "work").path,
      disk = disk,
      open = open,
      prefs = prefs,
      afterRestore = afterRestore,
      livePath = live,
      // As the iPhone makes the new database a restore over damaged data goes into.
      fresh = live?.let { { folder: String -> waypointDatabaseBuilder(DatabasePlace(folder)).build() } },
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
    assertEquals(BackupChoice.Problem(BackupWords.CANT_COPY), backups.prepare(File(home, "not-there.db").path), "A file that's gone was never looked at")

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
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000009'"), "What the backup doesn't hold isn't sent as deleted, and comes back from the PC")
    assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE uid = 'pref:teller_setup'"))
  }

  @Test
  fun a_restore_makes_no_delete_of_its_own() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    SyncDbTesting.turnOn(db, "77d0e1aa", wall = clock.toEpochMilliseconds())
    val backups = backups(db, syncOn = true)
    val deleted = "7b000000-0000-4000-8000-000000000007"
    db.exec("INSERT INTO items (kind, title, done, canceled, uid) VALUES ('Task', 'Made up, deleted here', 0, 0, '$deleted')")
    db.exec("INSERT INTO item_history (happened_at, action, item_id, kind, title, hidden, uid, changed_at) SELECT '2026-12-08T10:00:00', 'Created', id, 'Task', title, 0, uid || 'h', '' FROM items WHERE uid = '$deleted'")
    db.exec("UPDATE items SET canceled = 1 WHERE uid = '$deleted'")
    val gone = "SELECT group_concat(uid || ' ' || gone) FROM (SELECT uid, gone FROM sync_rows WHERE uid LIKE '$deleted%' ORDER BY uid)"
    val deletedAt = db.one(gone)
    assertEquals(2, deletedAt!!.split(",").size)
    val file = backups.backUp()
    // Undo, and something made since.
    db.exec("UPDATE items SET canceled = 0 WHERE uid = '$deleted'")
    db.exec("INSERT INTO items (kind, title, done, canceled, uid) VALUES ('Task', 'Made up after', 0, 0, '7b000000-0000-4000-8000-000000000009')")
    assertNull(db.one("SELECT gone FROM sync_rows WHERE uid = '$deleted'"))
    clock += 60.seconds
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertEquals("1", db.one("SELECT canceled FROM items WHERE uid = '$deleted'"))
    assertEquals(deletedAt, db.one(gone), "The item and its History keep the delete the backup has, so what the PC has since is newer")
    assertEquals(deletedAt, db.one("SELECT group_concat(uid || ' ' || gone) FROM (SELECT uid, gone FROM sync_rows WHERE gone IS NOT NULL ORDER BY uid)"), "Nothing else is sent as deleted")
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

  // A restore over damaged data (StagedRestore). The damage is written over the closed file, as a failing disk would.

  private fun liveFile(name: String) = File(home, "$name/${WaypointDatabase.FILE_NAME}")

  private fun waitingFile(name: String) = File(liveFile(name).path + StagedRestore.ENDING)

  private fun copiesFolder() = File(home, "copies")

  private fun close(db: WaypointDatabase) {
    db.close()
    opened -= db
  }

  /** Writes [length] bytes of rubbish over the closed database of [name], from [at]. */
  private fun spoil(name: String, at: Long, length: Int) {
    RandomAccessFile(liveFile(name), "rw").use { f ->
      f.seek(at)
      f.write(ByteArray(length) { (it * 31 + 7).toByte() })
    }
  }

  /** Where "notes" damage starts in the file of [name], and how long it is. */
  private fun spoiled(name: String) = liveFile(name).length() / 2 / 4096 * 4096 to 4096 * 6

  private fun slice(file: File, at: Long, length: Int): ByteArray = RandomAccessFile(file, "r").use { f -> ByteArray(length).also { f.seek(at); f.readFully(it) } }

  /** Whether reading [query] from the file at [path] meets damage. */
  private fun damagedAt(path: String, query: String): Boolean = runCatching { fileRows(path, query) }.exceptionOrNull()?.let(BackupSql::isDamage) == true

  /** Rows enough that the notes fill most of the file, so rubbish in its middle lands in them and nowhere else. */
  private suspend fun WaypointDatabase.fill() {
    seed()
    for (i in 1..80) exec("INSERT INTO notes (title, body, created_at, uid, changed_at) VALUES ('Made up filler $i', '${"made up ".repeat(700)}', '2026-12-01T10:00:00', '7c000000-0000-4000-8000-${i.toString().padStart(12, '0')}', '2026-12-01T10:00:00Z')")
  }

  private suspend fun WaypointDatabase.shape(): List<String> =
    write { sql ->
      sql.rows("SELECT title, uid, changed_at FROM items ORDER BY id").map { "item ${it["title"]} ${it["uid"]} ${it["changed_at"]}" } +
        sql.rows("SELECT count(*) AS n, sum(length(body)) AS size FROM notes").map { "notes ${it["n"]} ${it["size"]}" } +
        sql.rows("SELECT uid, value FROM preferences ORDER BY uid").map { "pref ${it["uid"]} ${it["value"]}" }
    }

  /** A paired phone with a backup, a row made after it, and then damage: in its notes, its header, or one index. */
  private suspend fun damagedPhone(name: String, damage: String): Triple<String, List<String>, String?> {
    val db = database(name)
    db.fill()
    SyncDbTesting.turnOn(db, "77d0e1aa", wall = clock.toEpochMilliseconds())
    val expected = db.shape().filterNot { "pref:teller_setup" in it }
    val file = File(home, "picked-$name.db").also { File(backups(db, syncOn = true).backUp()).copyTo(it) }.path
    db.exec("INSERT INTO items (kind, title, done, canceled, uid) VALUES ('Task', 'Made up after', 0, 0, '7b000000-0000-4000-8000-000000000009')")
    val epoch = db.one("SELECT epoch FROM sync_clock")
    val index = db.one("SELECT rootpage FROM sqlite_master WHERE type = 'index' AND tbl_name = 'items' ORDER BY name LIMIT 1")!!.toLong()
    close(db)
    val live = liveFile(name)
    when (damage) {
      "notes" -> spoiled(name).let { (at, length) -> spoil(name, at, length) }
      "header" -> spoil(name, 0, 100)
      "index" -> spoil(name, (index - 1) * 4096, 4096)
    }
    clock += 60.seconds
    assertEquals(expected.size, expected.toSet().size)
    return Triple(file, expected, epoch)
  }

  /** The next start, as the app does it: the waiting restore goes in before the database is opened. */
  private fun startAgain(name: String): Pair<Boolean, WaypointDatabase> {
    val went = StagedRestore.putInPlace(FileBackupDisk(), liveFile(name).path) { driver.open(it) }
    return went to database(name)
  }

  @Test
  fun a_restore_over_damaged_data_keeps_it_as_it_was_and_goes_in_at_the_next_start() = runBlocking<Unit> {
    val (file, expected, epoch) = damagedPhone("phone", "notes")
    val (at, length) = spoiled("phone")
    val rubbish = slice(liveFile("phone"), at, length)
    val db = database("phone")
    val prefs = MemoryKeyValues()
    val backups = backups(db, syncOn = true, live = liveFile("phone").path, prefs = prefs)
    assertFalse(backups.backUpIfDue(), "The rows can't all be read")

    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(choice.chosen), "It isn't called restored yet")

    // The damaged database is kept file for file, damage and all, and isn't offered as a copy to restore.
    val kept = File(copiesFolder(), "waypoint-2026-12-08-140609-damaged.db")
    assertContentEquals(rubbish, slice(kept, at, length))
    assertEquals("Made up after", fileRows(kept.path, "SELECT title FROM items WHERE uid = '7b000000-0000-4000-8000-000000000009'").single(), "What can still be read of it is all there")
    assertTrue(damagedAt(kept.path, "SELECT sum(length(body)) FROM notes"))
    assertEquals(emptyList(), backups.copies.value)
    // Nothing has changed yet, and the restore waits beside the database, whole.
    assertEquals("Made up after", db.one("SELECT title FROM items WHERE uid = '7b000000-0000-4000-8000-000000000009'"))
    close(db)
    assertContentEquals(rubbish, slice(liveFile("phone"), at, length))
    assertTrue(waitingFile("phone").exists())
    assertEquals(listOf("delete"), fileRows(waitingFile("phone").path, "PRAGMA journal_mode"), "One file on its own")
    assertFalse(File(home, "work/restored").list().orEmpty().isNotEmpty(), "Nothing is left where it was made ready")

    val (went, restored) = startAgain("phone")
    assertTrue(went)
    assertFalse(waitingFile("phone").exists())
    assertEquals(expected, restored.shape(), "Everything the backup holds is back")
    assertEquals("ok", restored.one("PRAGMA integrity_check"), "The damage is gone with the old file")
    // Sync's restore rule, from what the damaged data could still say.
    assertEquals("77d0e1aa", restored.one("SELECT device FROM sync_clock"), "Still this phone, so the pairing holds")
    assertNotEquals(epoch, restored.one("SELECT epoch FROM sync_clock"))
    assertNull(restored.one("SELECT gone FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000001'"))
    assertEquals("0", restored.one("SELECT count(*) FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000009'"), "What the backup doesn't hold isn't sent as deleted, and comes back from the PC")

    // What follows a restore runs once the app is up, once.
    var after = 0
    val next = backups(restored, syncOn = true, live = liveFile("phone").path, prefs = prefs, afterRestore = { after++ })
    next.finishRestore(putInPlace = went)
    next.finishRestore()
    assertEquals(1, after)
    assertTrue(next.backUpIfDue(), "Copies work again")
  }

  @Test
  fun data_that_is_no_longer_a_database_is_restored_over_and_sends_nothing_as_deleted() = runBlocking<Unit> {
    val (file, expected, _) = damagedPhone("phone", "header")
    val db = database("phone")
    val backups = backups(db, syncOn = true, live = liveFile("phone").path)
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(choice.chosen))
    assertTrue(damagedAt(File(copiesFolder(), "waypoint-2026-12-08-140609-damaged.db").path, "SELECT count(*) FROM items"))
    close(db)

    // A start is a new process. Here the old one's failed opening still holds the file (on Windows nothing can
    // take a held file's place), so the start is played in a copy of the folder.
    File(home, "phone").copyRecursively(File(home, "started"))
    assertTrue(damagedAt(liveFile("started").path, "SELECT count(*) FROM items"), "Nothing has changed yet")
    val (went, restored) = startAgain("started")
    assertTrue(went)
    assertEquals(expected, restored.shape())
    // Nothing of sync's could be read: the id it's paired under stands in, and what was here is not sent as deleted.
    assertEquals("77d0e1aa", restored.one("SELECT device FROM sync_clock"))
    assertEquals("0", restored.one("SELECT count(*) FROM sync_rows WHERE gone IS NOT NULL"))
    assertEquals("0", restored.one("SELECT count(*) FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000009'"))
    assertNull(restored.one("SELECT gone FROM sync_rows WHERE uid = '7b000000-0000-4000-8000-000000000001'"), "What the backup holds is stamped to win")
  }

  @Test
  fun damage_that_stops_the_write_but_not_the_copy_ends_the_same_way_with_the_usual_copy() = runBlocking<Unit> {
    val (file, expected, _) = damagedPhone("phone", "index")
    val db = database("phone")
    val backups = backups(db, syncOn = true, live = liveFile("phone").path)
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(choice.chosen))
    assertEquals(listOf("waypoint-2026-12-08-140609-before-restore.db"), backups.copies.value.map { it.name }, "Every row could be read, so the copy is a real one")
    assertEquals(emptyList(), copiesFolder().list().orEmpty().filter { BackupFormat.DAMAGED_COPY in it })
    assertEquals("Made up after", db.one("SELECT title FROM items WHERE uid = '7b000000-0000-4000-8000-000000000009'"), "The write was undone")
    close(db)

    val (went, restored) = startAgain("phone")
    assertTrue(went)
    assertEquals(expected, restored.shape())
    assertEquals("ok", restored.one("PRAGMA integrity_check"))
  }

  @Test
  fun a_daily_copy_that_couldnt_be_made_is_known_until_one_is() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    var isFull = true
    val backups = backups(db, open = { if (isFull) throw SQLiteException("Error code: 13, message: database or disk is full") else driver.open(it) })
    assertFalse(backups.dailyFailed.value)
    assertFalse(backups.backUpIfDue())
    assertTrue(backups.dailyFailed.value)

    isFull = false
    assertTrue(backups.backUpIfDue())
    assertFalse(backups.dailyFailed.value)

    // With today's copy there, nothing is due, so there's nothing to say.
    isFull = true
    assertFalse(backups.backUpIfDue())
    assertFalse(backups.dailyFailed.value)
  }

  @Test
  fun a_copy_that_fails_for_another_reason_still_stops_the_restore_with_nothing_changed() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val healthy = backups(db, live = liveFile("phone").path)
    val file = File(home, "picked.db").also { File(healthy.backUp()).copyTo(it) }.path
    db.exec("INSERT INTO items (kind, title, done, canceled) VALUES ('Task', 'Made up later', 0, 0)")
    val before = db.dump()
    clock += 60.seconds

    // The phone is full: the copy from before the restore can't be written.
    val full = backups(db, live = liveFile("phone").path, open = { if (it.endsWith("-before-restore.db.partial")) throw SQLiteException("Error code: 13, message: database or disk is full") else driver.open(it) })
    val choice = full.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_FAILED, full.restore(choice.chosen))
    assertEquals(before, db.dump())
    assertEquals(emptyList(), copiesFolder().list().orEmpty().toList(), "No copy of any kind is left")
    assertFalse(waitingFile("phone").exists())
  }

  @Test
  fun damaged_data_that_cant_be_kept_stops_the_restore_too() = runBlocking<Unit> {
    val (file, _, _) = damagedPhone("phone", "notes")
    val db = database("phone")
    val fullDisk =
      object : BackupDisk by FileBackupDisk() {
        override fun copy(from: String, to: String) = if (BackupFormat.DAMAGED_COPY in to) throw NoRoomException() else FileBackupDisk().copy(from, to)
      }
    val backups = backups(db, syncOn = true, live = liveFile("phone").path, disk = fullDisk)
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_FAILED, backups.restore(choice.chosen))
    assertEquals(emptyList(), copiesFolder().list().orEmpty().toList())
    assertFalse(waitingFile("phone").exists())
    assertEquals("Made up after", db.one("SELECT title FROM items WHERE uid = '7b000000-0000-4000-8000-000000000009'"), "Nothing changed")
    close(db)
    val (went, _) = startAgain("phone")
    assertFalse(went, "Nothing waits for the next start")
  }

  @Test
  fun a_restore_cut_short_at_any_point_leaves_the_old_data_or_the_whole_restore() = runBlocking<Unit> {
    val (file, expected, _) = damagedPhone("phone", "notes")
    val live = liveFile("phone").path
    val disk = FileBackupDisk()
    val open = { path: String -> driver.open(path) }
    val db = database("phone")
    var after = 0
    val prefs = MemoryKeyValues()
    val backups = backups(db, syncOn = true, live = live, prefs = prefs, afterRestore = { after++ })
    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORE_WAITS, backups.restore(choice.chosen))
    close(db)
    val ready = waitingFile("phone").readBytes()
    val damaged = liveFile("phone").readBytes()

    // Killed while the restore was still being named: the half-named file is cleared, and the old data stays.
    waitingFile("phone").renameTo(File(waitingFile("phone").path + ".partial"))
    assertFalse(StagedRestore.putInPlace(disk, live, open))
    assertFalse(File(waitingFile("phone").path + ".partial").exists())
    assertContentEquals(damaged, liveFile("phone").readBytes())

    // The phone lost power and the waiting file came back cut short: it's dropped, and the old data stays.
    waitingFile("phone").writeBytes(ready.copyOf(ready.size / 2))
    assertFalse(StagedRestore.putInPlace(disk, live, open))
    assertFalse(waitingFile("phone").exists())
    assertContentEquals(damaged, liveFile("phone").readBytes())
    // While a restore still waits, what follows one doesn't run.
    waitingFile("phone").writeBytes(ready)
    backups.finishRestore()
    assertEquals(0, after)

    // Killed after the old log and journal went but before the rename: the next start carries on. A log left from
    // the old file never reaches the restored one.
    File("$live-wal").writeBytes(ByteArray(4096) { 1 })
    File("$live-journal").writeBytes(ByteArray(512) { 2 })
    assertTrue(StagedRestore.putInPlace(disk, live, open))
    assertFalse(File("$live-wal").exists() || File("$live-journal").exists())
    assertContentEquals(ready, liveFile("phone").readBytes())
    assertFalse(StagedRestore.putInPlace(disk, live, open), "Once in, a start changes nothing more")

    // Killed after the rename, before what follows a restore ran: the start after that still runs it, once.
    val restored = database("phone")
    assertEquals(expected, restored.shape())
    val next = backups(restored, syncOn = true, live = live, prefs = prefs, afterRestore = { after++ })
    next.finishRestore(putInPlace = false)
    next.finishRestore(putInPlace = false)
    assertEquals(1, after)
  }

  @Test
  fun a_restore_that_goes_in_at_once_drops_one_still_waiting_and_clears_out_old_damaged_files() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val backups = backups(db, live = liveFile("phone").path)
    val file = backups.backUp()
    waitingFile("phone").writeBytes(ByteArray(10))
    copiesFolder().mkdirs()
    val old = listOf("waypoint-2026-11-24-090000-damaged.db", "waypoint-2026-11-24-090000-damaged.db-wal", "waypoint-2026-11-20-090000-damaged.db.partial").map { File(copiesFolder(), it).apply { writeBytes(ByteArray(10)) } }
    val recent = File(copiesFolder(), "waypoint-2026-11-25-090000-damaged.db").apply { writeBytes(ByteArray(10)) }

    val choice = backups.prepare(file)
    assertIs<BackupChoice.Ready>(choice)
    assertEquals(BackupWords.RESTORED, backups.restore(choice.chosen))
    assertFalse(waitingFile("phone").exists(), "The older restore would have gone in over this one at the next start")
    assertEquals(emptyList(), old.filter { it.exists() }, "Kept for ${BackupFormat.KEPT} days")
    assertTrue(recent.exists())
    assertEquals(listOf("waypoint-2026-12-08-140509-before-restore.db"), backups.copies.value.map { it.name }, "A damaged file is never listed")
  }

  @Test
  fun only_damage_is_read_as_damage() {
    assertTrue(BackupSql.isDamage(SQLiteException("Error code: 11, message: database disk image is malformed")))
    assertTrue(BackupSql.isDamage(SQLiteException("Error code: 26, message: file is not a database")))
    assertTrue(BackupSql.isDamage(SQLiteException("Error code: 267, message: database disk image is malformed")), "A narrower code for the same thing")
    assertTrue(BackupSql.isDamage(IllegalStateException("Made up wrapper", SQLiteException("Error code: 11"))))
    assertFalse(BackupSql.isDamage(SQLiteException("Error code: 13, message: database or disk is full")))
    assertFalse(BackupSql.isDamage(SQLiteException("Error code: 5, message: database is locked")))
    assertFalse(BackupSql.isDamage(IllegalStateException("Error code: 11")))
  }

  @Test
  fun a_file_that_cant_be_copied_in_says_what_happened() = runBlocking<Unit> {
    val db = database("phone")
    db.seed()
    val file = backups(db).backUp()
    var problem: Exception = NoRoomException()
    val failing =
      object : BackupDisk by FileBackupDisk() {
        override fun copy(from: String, to: String): Unit = throw problem
      }
    val backups = backups(db, disk = failing)
    assertEquals(BackupChoice.Problem(BackupWords.NO_ROOM), backups.prepare(file), "The phone is full: the file was never looked at")
    problem = IllegalStateException("Made up: the file couldn't be read")
    assertEquals(BackupChoice.Problem(BackupWords.CANT_COPY), backups.prepare(file))
    assertTrue("isn't a Waypoint backup" !in BackupWords.NO_ROOM + BackupWords.CANT_COPY)
    assertFalse(File(home, "work/restore-pick.db").exists())

    // The same for one of the copies on the phone.
    val healthy = backups(db)
    assertTrue(healthy.backUpIfDue())
    problem = NoRoomException()
    assertEquals(BackupChoice.Problem(BackupWords.NO_ROOM), backups.prepare(healthy.copies.value.single()))
    assertEquals("2", db.one("SELECT count(*) FROM items"), "Nothing changed")
  }
}
